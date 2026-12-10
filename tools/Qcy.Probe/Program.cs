// Raw protocol probe for reverse engineering.
//
//   Qcy.Probe sweep [from] [to]      read-only: send `FE <op>` for each opcode, print replies
//   Qcy.Probe chars                  read every readable A001 characteristic
//   Qcy.Probe listen [seconds]       print every notification (use touch gestures meanwhile)
//   Qcy.Probe send <op> <hex params> write one command, then read the opcode back
//
// Output never includes Bluetooth addresses.
using System.Collections.Concurrent;
using System.Globalization;
using Qcy.Core.Bluetooth;
using Qcy.Core.Protocol;
using Qcy.WinBle;

var mode = args.FirstOrDefault()?.ToLowerInvariant() ?? "sweep";
var transport = new WindowsBluetoothTransport();

await using var connection = await ConnectAsync(transport);
Console.WriteLine($"Connected: {connection.Name}");

var replies = new BlockingCollection<(DateTime At, Guid Uuid, byte[] Value)>();
connection.ValueChanged += (_, e) => replies.Add((DateTime.Now, e.CharacteristicUuid, e.Value));
await connection.SubscribeAsync(QcyUuids.Notification);
if (connection.Characteristics.Any(c => c.Uuid == QcyUuids.Battery && c.CanNotify))
{
    await connection.SubscribeAsync(QcyUuids.Battery);
}

switch (mode)
{
    case "sweep":
    {
        var from = args.Length > 1 ? ParseByte(args[1]) : (byte)0x00;
        var to = args.Length > 2 ? ParseByte(args[2]) : (byte)0x5F;
        for (var op = (int)from; op <= to; op++)
        {
            if (op == 0xFE)
            {
                continue;
            }

            Drain();
            await Send(QcyPacket.Pack(0xFE, [(byte)op]));
            var got = Collect(TimeSpan.FromMilliseconds(700));
            Console.WriteLine(got.Count == 0
                ? $"0x{op:X2}  —"
                : $"0x{op:X2}  " + string.Join("  ", got.Select(Describe)));
        }

        break;
    }

    case "chars":
        foreach (var c in connection.Characteristics.OrderBy(c => c.Uuid))
        {
            var label = c.Uuid.ToString("D")[4..8];
            if (!c.CanRead)
            {
                Console.WriteLine($"{label}  (not readable) write={c.CanWrite} notify={c.CanNotify}");
                continue;
            }

            try
            {
                Console.WriteLine($"{label}  {Convert.ToHexString(await connection.ReadAsync(c.Uuid))}");
            }
            catch (Exception ex)
            {
                Console.WriteLine($"{label}  read failed: {ex.Message}");
            }
        }

        break;

    case "listen":
    {
        var seconds = args.Length > 1 ? int.Parse(args[1], CultureInfo.InvariantCulture) : 60;
        Console.WriteLine($"Listening {seconds}s…");
        var end = DateTime.Now.AddSeconds(seconds);
        while (DateTime.Now < end)
        {
            if (replies.TryTake(out var r, 250))
            {
                Console.WriteLine($"{r.At:HH:mm:ss.fff}  {Label(r.Uuid)}  {Convert.ToHexString(r.Value)}  {Describe(r)}");
            }
        }

        break;
    }

    case "send":
    {
        var op = ParseByte(args[1]);
        var parameters = Convert.FromHexString(string.Concat(args.Skip(2)).Replace(" ", ""));
        Drain();
        await Send(QcyPacket.Pack(op, parameters));
        var ack = Collect(TimeSpan.FromMilliseconds(900));
        Console.WriteLine("ack:  " + (ack.Count == 0 ? "—" : string.Join("  ", ack.Select(Describe))));
        await Send(QcyPacket.Pack(0xFE, [op]));
        var back = Collect(TimeSpan.FromMilliseconds(900));
        Console.WriteLine("read: " + (back.Count == 0 ? "—" : string.Join("  ", back.Select(Describe))));
        break;
    }

    default:
        Console.Error.WriteLine("modes: sweep | chars | listen | send");
        return 1;
}

return 0;

async Task Send(byte[] packet)
{
    Console.WriteLine($"  tx {Convert.ToHexString(packet)}");
    await connection.WriteAsync(QcyUuids.Command, packet);
}

void Drain()
{
    while (replies.TryTake(out _))
    {
    }
}

List<(DateTime At, Guid Uuid, byte[] Value)> Collect(TimeSpan window)
{
    var list = new List<(DateTime, Guid, byte[])>();
    var end = DateTime.Now + window;
    while (DateTime.Now < end)
    {
        if (replies.TryTake(out var r, 50))
        {
            list.Add(r);
        }
    }

    return list;
}

static string Describe((DateTime At, Guid Uuid, byte[] Value) r)
{
    if (r.Uuid != QcyUuids.Notification)
    {
        return $"[{Label(r.Uuid)}] {Convert.ToHexString(r.Value)}";
    }

    var commands = QcyPacket.Parse(r.Value);
    return commands.Count == 0
        ? $"raw {Convert.ToHexString(r.Value)}"
        : string.Join(" | ", commands.Select(c => $"{c.Opcode:X2}: {Convert.ToHexString(c.Parameters)}"));
}

static string Label(Guid uuid) => uuid.ToString("D")[4..8];

static byte ParseByte(string text) =>
    byte.Parse(text.StartsWith("0x", StringComparison.OrdinalIgnoreCase) ? text[2..] : text, NumberStyles.HexNumber);

static async Task<IBluetoothDeviceConnection> ConnectAsync(WindowsBluetoothTransport transport)
{
    var saved = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "QcyControl", "device.txt");
    if (File.Exists(saved) && ulong.TryParse(File.ReadAllText(saved).Trim(), NumberStyles.HexNumber, null, out var address))
    {
        try
        {
            return await transport.ConnectAsync(new BluetoothDeviceInfo(
                "saved", "QCY", address, address, null, 0, short.MinValue, 0, 0, 0, false, false, false, DateTimeOffset.UtcNow));
        }
        catch
        {
            // fall through to scanning
        }
    }

    Console.WriteLine("Scanning…");
    var device = (await transport.ScanForQcyDevicesAsync(TimeSpan.FromSeconds(10))).FirstOrDefault()
        ?? throw new InvalidOperationException("No QCY earbuds found.");
    return await transport.ConnectAsync(device);
}
