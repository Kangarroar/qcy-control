using System.ComponentModel;
using Microsoft.UI.Dispatching;
using Qcy.Core.Bluetooth;
using Qcy.Core.Device;
using Qcy.Core.Protocol;
using Qcy.WinBle;

namespace Qcy.WinUI;

/// <summary>
/// Owns the connection and exposes the earbuds' state. The page reads plain values and calls the
/// Set* methods only from user input, so state updates never turn into writes.
/// </summary>
public sealed class MainViewModel : INotifyPropertyChanged, IAsyncDisposable
{
    private static readonly TimeSpan BatteryInterval = TimeSpan.FromSeconds(60);
    private static readonly TimeSpan AudioCheckInterval = TimeSpan.FromSeconds(5);
    private static readonly TimeSpan RetryDelay = TimeSpan.FromSeconds(15);
    private static readonly TimeSpan ScanDuration = TimeSpan.FromSeconds(10);

    // 0x17 = mode, scene, level. Verified by readback on MeloBuds Pro fw 2.0.6:
    // mode 01 ANC / 02 off / 03 transparency; ANC scene 05 adaptive (level fixed 0),
    // 01 indoor, 02 commuting, 03 noisy (level 0–3), 04 anti-wind (level 0).
    // Transparency sub-modes 00 and 01 take level 0–6; 02 has no level.
    public const byte ModeAnc = 0x01;
    public const byte ModeOff = 0x02;
    public const byte ModeTransparency = 0x03;
    private const byte SceneAdaptive = 0x05;
    private const byte DefaultLevel = 0x02;

    /// <summary>Scene byte and label, in display order.</summary>
    public static readonly (byte Scene, string Label)[] Scenes =
        [(0x05, "Adaptive"), (0x01, "Indoor"), (0x02, "Commute"), (0x03, "Noisy"), (0x04, "Wind")];

    /// <summary>
    /// Touch actions (000D key/action pairs). Keys from OpenQCY, checked on MeloBuds Pro by tapping:
    /// 01/02 L/R single, 03/04 L/R double, 05/06 L/R triple. Long press is not in this map.
    /// </summary>
    public static readonly (string Label, byte Action)[] TouchActions =
    [
        ("None", 0x00), ("Play / pause", 0x01), ("Previous", 0x02), ("Next", 0x03),
        ("Volume up", 0x05), ("Volume down", 0x06), ("Noise mode", 0x0B), ("Game mode", 0x07),
        ("Assistant", 0x04),
    ];

    private readonly WindowsBluetoothTransport _transport = new();
    private readonly DispatcherQueue _ui;
    private readonly CancellationTokenSource _lifetime = new();
    private readonly Task _loop;

    private QcyDeviceClient? _client;
    private QcyDeviceState? _state;
    private string _status = "Starting…";
    private string _message = "";
    private bool _busy;
    private bool _controlAnywhere = Settings.ControlAnywhere;

    public MainViewModel(DispatcherQueue ui)
    {
        _ui = ui;
        _loop = ConnectionLoopAsync(_lifetime.Token);
    }

    public event PropertyChangedEventHandler? PropertyChanged;

    // ── State ────────────────────────────────────────────────────────────
    public QcyDeviceState? State => _state;
    public string DeviceName => _state?.DeviceName ?? "QCY earbuds";
    public string Status => _status;
    public string Message => _message;
    public bool IsConnected => _client is not null && _state?.IsConnected == true;
    public bool CanControl => IsConnected && !_busy;
    /// <summary>Off (default): controls only while the buds' audio is connected to this PC.</summary>
    public bool ControlAnywhere => _controlAnywhere;

    /// <summary>Whether the device panels are shown at all.</summary>
    public bool ShowDevice => IsConnected || _controlAnywhere;

    public string Firmware => _state?.FirmwareVersion is { } fw ? $"Firmware {fw}" : "";

    public byte NoiseMode => _state?.NoiseMode switch
    {
        QcyNoiseMode.NoiseCancellation => ModeAnc,
        QcyNoiseMode.Transparency => ModeTransparency,
        QcyNoiseMode.Normal => ModeOff,
        _ => 0,
    };

    public byte Scene => NoiseMode is ModeAnc or ModeTransparency ? _state!.NoiseControl!.SubScene : (byte)0;
    public byte Level => NoiseMode is ModeAnc or ModeTransparency ? _state!.NoiseControl!.NoiseValue : (byte)0;

    /// <summary>How many strength steps the current mode accepts (0 = none).</summary>
    public int LevelCount =>
        NoiseMode == ModeAnc && SceneHasLevel(Scene) ? 4
        : NoiseMode == ModeTransparency && Scene is 0x00 or 0x01 ? 7
        : 0;

    public byte? TouchAction(byte key) =>
        _state?.KeyFunctions is { } map && map.TryGetValue(key, out var action) ? action : null;

    private static bool SceneHasLevel(byte scene) => scene is >= 0x01 and <= 0x03;

    // ── User actions ─────────────────────────────────────────────────────
    public void SetNoiseMode(byte mode) => _ = Run(client => mode switch
    {
        ModeOff => client.SetNoiseControlAsync(ModeOff, 0x00, 0x00),
        ModeAnc => client.SetNoiseControlAsync(ModeAnc, SceneAdaptive, 0x00),
        _ => client.SetNoiseControlAsync(ModeTransparency, 0x01, 0x04),
    });

    public void SetScene(byte scene)
    {
        var level = SceneHasLevel(scene) ? (SceneHasLevel(Scene) ? Level : DefaultLevel) : (byte)0x00;
        _ = Run(client => client.SetNoiseControlAsync(ModeAnc, scene, level));
    }

    public void SetLevel(byte level)
    {
        var mode = NoiseMode;
        var scene = Scene;
        _ = Run(client => client.SetNoiseControlAsync(mode, scene, level));
    }

    public void SetGameMode(bool on) => _ = Run(client => client.SetGameModeAsync(on));
    public void SetWearDetection(bool on) => _ = Run(client => client.SetWearDetectionAsync(on));
    public void SetSleepMode(bool on) => _ = Run(client => client.SetSleepModeAsync(on));
    public void SetTouch(byte key, byte action) => _ = Run(client => client.SetKeyActionAsync(key, action));

    public void SetMultipoint(bool on) => _ = Run(async client =>
    {
        await client.SetMultipointAsync(on);
        SetMessage("The buds restart to apply this · reconnecting");
    });

    public void SetLdac(bool on) => _ = Run(async client =>
    {
        await client.SetLdacAsync(on);
        SetMessage("The buds restart to apply this · reconnecting");
    });

    public void SetPromptVolume(double value)
    {
        if (_state?.PromptVolume is not { } current || Math.Abs(current - value) < 0.5)
        {
            return;
        }

        var percentage = value / _state.PromptVolumeMaximum * 100;
        _ = Run(client => client.SetPromptVolumeAsync(percentage));
    }

    public void SetControlAnywhere(bool on)
    {
        _controlAnywhere = on;
        Settings.ControlAnywhere = on;
        Raise();
    }

    public void Refresh() => _ = Run(client => client.RefreshAsync());

    public void ClearMessage() => SetMessage("");

    public async ValueTask DisposeAsync()
    {
        _lifetime.Cancel();
        try
        {
            await _loop.WaitAsync(TimeSpan.FromSeconds(3));
        }
        catch
        {
            // Shutting down; nothing useful to report.
        }

        if (_client is { } client)
        {
            await client.DisposeAsync();
        }
    }

    // ── Connection lifecycle ─────────────────────────────────────────────
    private async Task ConnectionLoopAsync(CancellationToken cancellationToken)
    {
        await Task.Yield();
        while (!cancellationToken.IsCancellationRequested)
        {
            QcyDeviceClient? client = null;
            try
            {
                if (!await AudioAllowedAsync(cancellationToken))
                {
                    _ui.TryEnqueue(() =>
                    {
                        _status = "Not connected to this PC";
                        _state = null;
                        Raise();
                    });
                    await Task.Delay(AudioCheckInterval, cancellationToken);
                    continue;
                }

                SetStatus("Searching…");
                var connection = await ConnectAnyAsync(cancellationToken);
                if (connection is null)
                {
                    SetStatus("Not found · open the case or take a bud out");
                    await Task.Delay(RetryDelay, cancellationToken);
                    continue;
                }

                SetStatus("Reading settings…");
                client = await QcyDeviceClient.CreateAsync(connection, cancellationToken, TraceLog.Write);
                DeviceStore.Save(connection.BluetoothAddress);

                var lost = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
                client.StateChanged += (_, state) =>
                {
                    if (!state.IsConnected)
                    {
                        lost.TrySetResult();
                    }

                    _ui.TryEnqueue(() => Apply(state));
                };

                var connected = client;
                _ui.TryEnqueue(() =>
                {
                    _client = connected;
                    _status = "Connected";
                    Apply(connected.State);
                });

                // Poll battery once a minute; drop the link if the buds' audio moves to another device
                // (unless control-anywhere is on).
                var sinceBattery = TimeSpan.Zero;
                while (!lost.Task.IsCompleted)
                {
                    var finished = await Task.WhenAny(lost.Task, Task.Delay(AudioCheckInterval, cancellationToken));
                    cancellationToken.ThrowIfCancellationRequested();
                    if (finished == lost.Task)
                    {
                        break;
                    }

                    if (!await AudioAllowedAsync(cancellationToken))
                    {
                        break;
                    }

                    sinceBattery += AudioCheckInterval;
                    if (sinceBattery >= BatteryInterval)
                    {
                        sinceBattery = TimeSpan.Zero;
                        try
                        {
                            await client.RefreshBatteryAsync(cancellationToken);
                        }
                        catch (Exception) when (!cancellationToken.IsCancellationRequested)
                        {
                            // A missed battery poll is harmless; the next one retries.
                        }
                    }
                }

                _ui.TryEnqueue(() => _client = null);
                await client.DisposeAsync();
                SetStatus("Disconnected · reconnecting");
                await Task.Delay(TimeSpan.FromSeconds(3), cancellationToken);
            }
            catch (OperationCanceledException) when (cancellationToken.IsCancellationRequested)
            {
                return;
            }
            catch (Exception exception)
            {
                _ui.TryEnqueue(() => _client = null);
                if (client is not null)
                {
                    await client.DisposeAsync();
                }

                SetStatus("Connection failed · retrying");
                SetMessage(FirstLine(exception.Message));
                try
                {
                    await Task.Delay(RetryDelay, cancellationToken);
                }
                catch (OperationCanceledException)
                {
                    return;
                }
            }
        }
    }

    /// <summary>Last known address first, then Windows' cached A001 services, then a fresh scan.</summary>
    private async Task<IBluetoothDeviceConnection?> ConnectAnyAsync(CancellationToken cancellationToken)
    {
        if (DeviceStore.Load() is { } saved)
        {
            var connection = await TryConnectAsync(Remembered(saved), cancellationToken);
            if (connection is not null)
            {
                return connection;
            }
        }

        foreach (var device in await _transport.FindPairedQcyDevicesAsync(cancellationToken))
        {
            var connection = await TryConnectAsync(device, cancellationToken);
            if (connection is not null)
            {
                return connection;
            }
        }

        SetStatus("Scanning…");
        foreach (var device in await _transport.ScanForQcyDevicesAsync(ScanDuration, cancellationToken))
        {
            var connection = await TryConnectAsync(device, cancellationToken);
            if (connection is not null)
            {
                return connection;
            }
        }

        return null;
    }

    private async Task<bool> AudioAllowedAsync(CancellationToken cancellationToken)
    {
        if (_controlAnywhere)
        {
            return true;
        }

        try
        {
            return await _transport.IsQcyAudioConnectedAsync(cancellationToken);
        }
        catch (Exception) when (!cancellationToken.IsCancellationRequested)
        {
            return true; // can't tell: don't lock the user out
        }
    }

    private async Task<IBluetoothDeviceConnection?> TryConnectAsync(BluetoothDeviceInfo device, CancellationToken cancellationToken)
    {
        try
        {
            return await _transport.ConnectAsync(device, cancellationToken);
        }
        catch (Exception) when (!cancellationToken.IsCancellationRequested)
        {
            return null;
        }
    }

    private static BluetoothDeviceInfo Remembered(ulong address) => new(
        "remembered", "QCY earbuds", address, address, null, 0, short.MinValue,
        0, 0, 0, false, false, false, DateTimeOffset.UtcNow);

    // ── Commands ─────────────────────────────────────────────────────────
    private async Task Run(Func<QcyDeviceClient, Task> action)
    {
        var client = _client;
        if (client is null || _busy)
        {
            Raise(); // snap controls back to the reported state
            return;
        }

        _busy = true;
        _message = "";
        Raise();
        try
        {
            await action(client);
        }
        catch (Exception exception)
        {
            _message = FirstLine(exception.Message);
        }
        finally
        {
            _busy = false;
            Apply(client.State);
        }
    }

    // ── Helpers ──────────────────────────────────────────────────────────
    private void Apply(QcyDeviceState state)
    {
        _state = state;
        Raise();
    }

    private void SetStatus(string status) => _ui.TryEnqueue(() =>
    {
        _status = status;
        Raise();
    });

    private void SetMessage(string message) => _ui.TryEnqueue(() =>
    {
        _message = message;
        Raise();
    });

    /// <summary>The surface is small; one refresh of everything keeps the page in sync.</summary>
    private void Raise() => PropertyChanged?.Invoke(this, new PropertyChangedEventArgs(string.Empty));

    private static string FirstLine(string text) => text.Split('\n', 2)[0].Trim();
}

/// <summary>Raw protocol trace (tx/rx hex) for reverse engineering. No addresses are logged.</summary>
internal static class TraceLog
{
    private static readonly Lock Gate = new();
    private static readonly string FilePath = Path.Combine(
        Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "QcyControl", "trace.log");

    public static void Write(string line)
    {
        try
        {
            lock (Gate)
            {
                Directory.CreateDirectory(Path.GetDirectoryName(FilePath)!);
                if (File.Exists(FilePath) && new FileInfo(FilePath).Length > 1_000_000)
                {
                    File.Delete(FilePath);
                }

                File.AppendAllText(FilePath, $"{DateTime.Now:yyyy-MM-dd HH:mm:ss.fff}  {line}{Environment.NewLine}");
            }
        }
        catch (IOException)
        {
        }
    }
}

/// <summary>Remembers the last control address locally so reconnecting skips the scan.</summary>
internal static class DeviceStore
{
    private static readonly string FilePath = Path.Combine(
        Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "QcyControl", "device.txt");

    public static ulong? Load()
    {
        try
        {
            return File.Exists(FilePath) && ulong.TryParse(
                File.ReadAllText(FilePath).Trim(), System.Globalization.NumberStyles.HexNumber, null, out var address)
                ? address
                : null;
        }
        catch (IOException)
        {
            return null;
        }
    }

    public static void Save(ulong address)
    {
        try
        {
            Directory.CreateDirectory(Path.GetDirectoryName(FilePath)!);
            File.WriteAllText(FilePath, address.ToString("X12"));
        }
        catch (IOException)
        {
        }
    }
}

/// <summary>App preferences, one key=value per line in %LOCALAPPDATA%\QcyControl\settings.txt.</summary>
internal static class Settings
{
    private static readonly string FilePath = Path.Combine(
        Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "QcyControl", "settings.txt");

    public static bool ControlAnywhere
    {
        get => Read("control_anywhere") == "1";
        set => Write("control_anywhere", value ? "1" : "0");
    }

    private static Dictionary<string, string> Load()
    {
        try
        {
            return File.Exists(FilePath)
                ? File.ReadAllLines(FilePath)
                    .Select(line => line.Split('=', 2))
                    .Where(parts => parts.Length == 2)
                    .ToDictionary(parts => parts[0].Trim(), parts => parts[1].Trim())
                : [];
        }
        catch (IOException)
        {
            return [];
        }
    }

    private static string? Read(string key) => Load().GetValueOrDefault(key);

    private static void Write(string key, string value)
    {
        try
        {
            var values = Load();
            values[key] = value;
            Directory.CreateDirectory(Path.GetDirectoryName(FilePath)!);
            File.WriteAllLines(FilePath, values.Select(pair => $"{pair.Key}={pair.Value}"));
        }
        catch (IOException)
        {
        }
    }
}
