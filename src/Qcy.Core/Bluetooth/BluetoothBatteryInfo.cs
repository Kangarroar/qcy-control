namespace Qcy.Core.Bluetooth;

public sealed record BluetoothBatteryInfo(
    string DeviceName,
    byte Percentage,
    bool IsConnected);
