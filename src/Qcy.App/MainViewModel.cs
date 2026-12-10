using System.ComponentModel;
using System.Globalization;
using System.IO;
using System.Windows.Input;
using System.Windows.Threading;
using Qcy.Core.Bluetooth;
using Qcy.Core.Device;
using Qcy.Core.Protocol;
using Qcy.WinBle;

namespace Qcy.App;

public sealed class MainViewModel : INotifyPropertyChanged, IAsyncDisposable
{
    private static readonly TimeSpan BatteryInterval = TimeSpan.FromSeconds(60);
    private static readonly TimeSpan RetryDelay = TimeSpan.FromSeconds(15);
    private static readonly TimeSpan ScanDuration = TimeSpan.FromSeconds(10);

    private readonly WindowsBluetoothTransport _transport = new();
    private readonly Dispatcher _ui;
    private readonly CancellationTokenSource _lifetime = new();
    private readonly Task _loop;

    private QcyDeviceClient? _client;
    private QcyDeviceState? _state;
    private string _status = "Starting…";
    private string _message = "";
    private bool _busy;

    public MainViewModel(Dispatcher ui)
    {
        _ui = ui;
        SetNoiseCommand = new AsyncCommand(parameter => Run(client => (string)parameter! switch
        {
            "Off" => client.SetNoiseControlAsync(ModeOff, 0x00, 0x00),
            "Anc" => client.SetNoiseControlAsync(ModeAnc, SceneAdaptive, 0x00),
            _ => client.SetNoiseControlAsync(ModeTransparency, 0x01, 0x04),
        }));
        SetSceneCommand = new AsyncCommand(parameter => Run(client =>
        {
            var scene = byte.Parse((string)parameter!);
            var level = SceneHasLevel(scene)
                ? (SceneHasLevel(Scene) ? Level : DefaultLevel)
                : (byte)0x00;
            return client.SetNoiseControlAsync(ModeAnc, scene, level);
        }));
        SetLevelCommand = new AsyncCommand(parameter => Run(client =>
        {
            var level = Convert.ToByte(parameter, CultureInfo.InvariantCulture);
            return IsTransparency
                ? client.SetNoiseControlAsync(ModeTransparency, Scene, level)
                : client.SetNoiseControlAsync(ModeAnc, Scene, level);
        }));
        ToggleGameModeCommand = new AsyncCommand(_ => Run(client =>
            client.SetGameModeAsync(client.State.GameModeEnabled != true)));
        ToggleWearCommand = new AsyncCommand(_ => Run(client =>
            client.SetWearDetectionAsync(client.State.WearDetectionEnabled != true)));
        ToggleMultipointCommand = new AsyncCommand(_ => Run(async client =>
        {
            await client.SetMultipointAsync(client.State.MultipointEnabled != true);
            SetMessage("Earbuds restart to apply this · reconnecting");
        }));
        ToggleLdacCommand = new AsyncCommand(_ => Run(async client =>
        {
            await client.SetLdacAsync(client.State.LdacEnabled != true);
            SetMessage("Earbuds restart to apply this · reconnecting");
        }));
        ToggleSleepCommand = new AsyncCommand(_ => Run(client =>
            client.SetSleepModeAsync(client.State.SleepModeEnabled != true)));
        SetTouchCommand = new AsyncCommand(parameter => Run(async client =>
        {
            var choice = (TouchChoice)parameter!;
            await client.SetKeyActionAsync(choice.Key, choice.Action);
            SetMessage("Saved · put the buds in the case once to apply");
        }));
        RefreshCommand = new AsyncCommand(_ => Run(client => client.RefreshAsync()));
        _loop = ConnectionLoopAsync(_lifetime.Token);
    }

    public event PropertyChangedEventHandler? PropertyChanged;

    // 0x17 = mode, scene, level. Values verified by readback on MeloBuds Pro fw 2.0.6:
    // mode 01 ANC / 02 off / 03 transparency; ANC scene 05 adaptive (level fixed 0),
    // 01 indoor, 02 commuting, 03 noisy (level 0–3), 04 anti-wind (level 0).
    // Transparency sub-modes 00 and 01 take level 0–6; 02 has no level. Their meaning is not yet known.
    private const byte ModeAnc = 0x01;
    private const byte ModeOff = 0x02;
    private const byte ModeTransparency = 0x03;
    private const byte SceneAdaptive = 0x05;
    private const byte DefaultLevel = 0x02;

    public ICommand SetNoiseCommand { get; }
    public ICommand SetSceneCommand { get; }
    public ICommand SetLevelCommand { get; }
    public ICommand ToggleGameModeCommand { get; }
    public ICommand ToggleWearCommand { get; }
    public ICommand ToggleSleepCommand { get; }
    public ICommand SetTouchCommand { get; }
    public ICommand ToggleMultipointCommand { get; }
    public ICommand ToggleLdacCommand { get; }
    public ICommand RefreshCommand { get; }

    // ── Header ───────────────────────────────────────────────────────────
    public string DeviceName => _state?.DeviceName ?? "QCY earbuds";
    public string Status => _status;
    public bool IsConnected => _client is not null && _state?.IsConnected == true;
    public bool CanControl => IsConnected && !_busy;
    public string Message => _message;
    public string Firmware => _state?.FirmwareVersion is { } fw ? $"Firmware {fw}" : "";

    // ── Battery ──────────────────────────────────────────────────────────
    public string LeftText => Percent(_state?.Battery.Left);
    public string RightText => Percent(_state?.Battery.Right);
    public string CaseText => Percent(_state?.Battery.Case);
    public double LeftLevel => _state?.Battery.Left ?? 0;
    public double RightLevel => _state?.Battery.Right ?? 0;
    public double CaseLevel => _state?.Battery.Case ?? 0;
    public bool LeftLow => _state?.Battery.Left is < 20;
    public bool RightLow => _state?.Battery.Right is < 20;
    public bool CaseLow => _state?.Battery.Case is < 20;
    public string LeftNote => _state?.Battery.LeftCharging == true ? "Charging" : "";
    public string RightNote => _state?.Battery.RightCharging == true ? "Charging" : "";
    public string CaseNote => _state?.Battery.CaseCharging == true ? "Charging" : "";

    // ── Noise control ────────────────────────────────────────────────────
    public bool IsNoiseOff => _state?.NoiseMode == QcyNoiseMode.Normal;
    public bool IsAnc => _state?.NoiseMode == QcyNoiseMode.NoiseCancellation;
    public bool IsTransparency => _state?.NoiseMode == QcyNoiseMode.Transparency;

    private byte Scene => IsAnc || IsTransparency ? _state!.NoiseControl!.SubScene : (byte)0;
    private byte Level => IsAnc || IsTransparency ? _state!.NoiseControl!.NoiseValue : (byte)0;
    private static bool SceneHasLevel(byte scene) => scene is >= 0x01 and <= 0x03;

    /// <summary>How many strength steps the current mode accepts (0 = none).</summary>
    private int LevelCount =>
        IsAnc && SceneHasLevel(Scene) ? 4
        : IsTransparency && Scene is 0x00 or 0x01 ? 7
        : 0;

    public bool ShowLevel => LevelCount > 0;

    public IReadOnlyList<LevelOption> LevelOptions => Enumerable.Range(0, LevelCount)
        .Select(index => new LevelOption($"{index + 1}", (byte)index, Level == index))
        .ToArray();

    public bool IsSceneAdaptive => Scene == 0x05;
    public bool IsSceneIndoor => Scene == 0x01;
    public bool IsSceneCommuting => Scene == 0x02;
    public bool IsSceneNoisy => Scene == 0x03;
    public bool IsSceneAntiWind => Scene == 0x04;

    // ── Toggles ──────────────────────────────────────────────────────────
    public bool GameMode => _state?.GameModeEnabled == true;
    public bool HasGameMode => _state?.GameModeEnabled is not null;
    public bool WearDetection => _state?.WearDetectionEnabled == true;
    public bool HasWearDetection => _state?.WearDetectionProtocol is not null and not QcyWearDetectionProtocol.Unknown;
    public bool SleepMode => _state?.SleepModeEnabled == true;
    public bool HasSleepMode => _state?.SleepModeEnabled is not null;

    // ── Touch controls (000D key/action pairs; applied when the buds boot) ──
    // Keys and actions from OpenQCY, checked on MeloBuds Pro: 01 L single (0B cycles noise mode),
    // 02 R single, 03/04 L/R double, 05/06 L/R triple. Long press is not in this map.
    private static readonly (string Label, byte Action)[] TouchActions =
    [
        ("None", 0x00), ("Play / pause", 0x01), ("Previous", 0x02), ("Next", 0x03),
        ("Volume up", 0x05), ("Volume down", 0x06), ("Noise mode", 0x0B), ("Game mode", 0x07),
        ("Assistant", 0x04),
    ];

    public bool HasTouch => _state?.KeyFunctions.ContainsKey(0x01) == true;

    public IReadOnlyList<TouchRow> TouchRows =>
    [
        Row("Single", 0x01, 0x02),
        Row("Double", 0x03, 0x04),
        Row("Triple", 0x05, 0x06),
    ];

    private TouchRow Row(string gesture, byte left, byte right) => new(gesture, Cell(left), Cell(right));

    private TouchCell Cell(byte key)
    {
        var map = _state?.KeyFunctions;
        byte? current = map is not null && map.TryGetValue(key, out var value) ? value : null;
        var label = current is null ? "—" : TouchActions.FirstOrDefault(a => a.Action == current).Label ?? $"Action {current:X2}";
        var choices = TouchActions
            .Select(a => new TouchChoice(a.Label, key, a.Action, a.Action == current, SetTouchCommand))
            .ToArray();
        return new TouchCell(label, choices);
    }

    public bool Multipoint => _state?.MultipointEnabled == true;
    public bool HasMultipoint => _state?.MultipointEnabled is not null;
    public bool Ldac => _state?.LdacEnabled == true;
    public bool HasLdac => _state?.LdacEnabled is not null;

    // ── Prompt volume (raw device steps, 0..max) ─────────────────────────
    public double PromptVolumeMax => _state?.PromptVolumeMaximum ?? 15;
    public bool HasPromptVolume => _state?.PromptVolume is not null;
    public double PromptVolume => _state?.PromptVolume ?? 0;

    public void CommitPromptVolume(double value)
    {
        if (_state?.PromptVolume is not { } current || Math.Abs(current - value) < 0.5)
        {
            return;
        }

        var percentage = value / PromptVolumeMax * 100;
        _ = Run(client => client.SetPromptVolumeAsync(percentage));
    }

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

                    _ui.BeginInvoke(() => Apply(state));
                };

                _client = client;
                SetStatus("Connected");
                _ui.Invoke(() => Apply(client.State));

                while (!lost.Task.IsCompleted)
                {
                    var finished = await Task.WhenAny(lost.Task, Task.Delay(BatteryInterval, cancellationToken));
                    cancellationToken.ThrowIfCancellationRequested();
                    if (finished != lost.Task)
                    {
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

                _client = null;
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
                _client = null;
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

    private async Task<IBluetoothDeviceConnection?> TryConnectAsync(
        BluetoothDeviceInfo device,
        CancellationToken cancellationToken)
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
            Raise();
            return;
        }

        _busy = true;
        SetMessage("");
        Raise();
        try
        {
            await action(client);
        }
        catch (Exception exception)
        {
            SetMessage(FirstLine(exception.Message));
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

    private void SetStatus(string status) => _ui.BeginInvoke(() =>
    {
        _status = status;
        Raise();
    });

    private void SetMessage(string message) => _ui.BeginInvoke(() =>
    {
        _message = message;
        Raise();
    });

    /// <summary>The bound surface is small; refreshing everything keeps it simple and in sync.</summary>
    private void Raise() => PropertyChanged?.Invoke(this, new PropertyChangedEventArgs(string.Empty));

    private static string Percent(byte? value) => value is { } v ? $"{v}%" : "—";

    private static string FirstLine(string text) =>
        text.Split('\n', 2)[0].Trim();
}

/// <summary>Raw protocol trace (tx/rx hex) for reverse engineering. No addresses are logged.</summary>
internal static class TraceLog
{
    private static readonly object Gate = new();
    public static readonly string FilePath = Path.Combine(
        Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
        "QcyControl",
        "trace.log");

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
        Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
        "QcyControl",
        "device.txt");

    public static ulong? Load()
    {
        try
        {
            return File.Exists(FilePath) && ulong.TryParse(
                File.ReadAllText(FilePath).Trim(),
                System.Globalization.NumberStyles.HexNumber,
                null,
                out var address)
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

public sealed record LevelOption(string Label, byte Value, bool IsSelected);

public sealed record TouchRow(string Gesture, TouchCell Left, TouchCell Right);

public sealed record TouchCell(string Label, IReadOnlyList<TouchChoice> Choices);

/// <summary>Carries its command because menu items live outside the window's visual tree.</summary>
public sealed record TouchChoice(string Label, byte Key, byte Action, bool IsCurrent, ICommand Command);

internal sealed class AsyncCommand(Func<object?, Task> execute) : ICommand
{
    public event EventHandler? CanExecuteChanged
    {
        add { }
        remove { }
    }

    public bool CanExecute(object? parameter) => true;

    public async void Execute(object? parameter) => await execute(parameter);
}
