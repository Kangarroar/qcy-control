namespace Qcy.Core.Protocol;

public static class QcyUuids
{
    public static readonly Guid MainService = Guid.Parse("0000a001-0000-1000-8000-00805f9b34fb");
    public static readonly Guid Command = Guid.Parse("00001001-0000-1000-8000-00805f9b34fb");
    public static readonly Guid Notification = Guid.Parse("00001002-0000-1000-8000-00805f9b34fb");
    public static readonly Guid FirmwareVersion = Guid.Parse("00000007-0000-1000-8000-00805f9b34fb");
    public static readonly Guid Battery = Guid.Parse("00000008-0000-1000-8000-00805f9b34fb");
    public static readonly Guid Equalizer = Guid.Parse("0000000b-0000-1000-8000-00805f9b34fb");
    public static readonly Guid KeyFunctions = Guid.Parse("0000000d-0000-1000-8000-00805f9b34fb");

    public const ushort CompanyId = 0x521C;
    public const ushort N70BlackVendorId = 23872;
    public const ushort N70AlternateVendorId = 23877;
    public const ushort MeloBudsProVendorId = 19786;

    public static bool IsN70(ushort vendorId) =>
        vendorId is N70BlackVendorId or N70AlternateVendorId;

    public static bool IsMeloBudsPro(ushort vendorId) => vendorId == MeloBudsProVendorId;

    public static bool IsKnownModel(ushort vendorId) => IsN70(vendorId) || IsMeloBudsPro(vendorId);

    public static string ModelName(ushort vendorId) => vendorId switch
    {
        N70BlackVendorId or N70AlternateVendorId => "QCY MeloBuds N70",
        MeloBudsProVendorId => "QCY MeloBuds Pro",
        _ => $"QCY device ({vendorId})",
    };
}
