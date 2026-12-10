using System.ComponentModel;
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
        SetNoiseCommand = new AsyncCommand(parameter => Run(client => client.SetNoiseModeAsync(
            Enum.Parse<QcyNoiseMode>((string)parameter!))));
        ToggleGameModeCommand = new AsyncCommand(_ => Run(client =>
            client.SetGameModeAsync(client.State.GameModeEnabled != true)));
        ToggleWearCommand = new AsyncCommand(_ => Run(client =>
            client.SetWearDetectionAsync(client.State.WearDetectionEnabled != true)));
        RefreshCommand = new AsyncCommand(_ => Run(client => client.RefreshAsync()));
        _loop = ConnectionLoopAsync(_lifetime.Token);
    }

    public event PropertyChangedEventHandler? PropertyChanged;

    public ICommand SetNoiseCommand { get; }
    public ICommand ToggleGameModeCommand { get; }
    public ICommand ToggleWearCommand { get; }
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

    // ── Toggles ──────────────────────────────────────────────────────────
    public bool GameMode => _state?.GameModeEnabled == true;
    public bool HasGameMode => _state?.GameModeEnabled is not null;
    public bool WearDetection => _state?.WearDetectionEnabled == true;
    public bool HasWearDetection => _state?.WearDetectionProtocol is not null and not QcyWearDetectionProtocol.Unknown;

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
