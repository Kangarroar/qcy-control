// Raw protocol probe for reverse engineering.
//
//   Qcy.Probe sweep [from] [to]      read-only: send `FE <op>` for each opcode, print replies
//   Qcy.Probe chars                  read every readable A001 characteristic
//   Qcy.Probe listen [seconds]       print every notification (use touch gestures meanwhile)
//   Qcy.Probe send <op> <hex params> write one command, then read the opcode back
//   Qcy.Probe script <file>           one connection, one step per line:
//                                       send <op> <hex> | query <op> | read <char> | write <char> <hex> | wait <ms> | # note
//
// Set QCY_MATCH (e.g. "MeloBuds") to only accept devices whose name contains it.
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

    case "script":
    {
        foreach (var raw in File.ReadAllLines(args[1]))
        {
            var line = raw.Trim();
            if (line.Length == 0) continue;
            if (line.StartsWith('#'))
            {
                Console.WriteLine(line);
                continue;
            }

            var parts = line.Split(' ', StringSplitOptions.RemoveEmptyEntries);
            var hex = string.Concat(parts.Skip(2));
            Drain();
            switch (parts[0])
            {
                case "send":
                    await Send(QcyPacket.Pack(ParseByte(parts[1]), Convert.FromHexString(hex)));
                    Print("ack ", Collect(TimeSpan.FromMilliseconds(900)));
                    break;
                case "query":
                    await Send(QcyPacket.Pack(0xFE, [ParseByte(parts[1])]));
                    Print("read", Collect(TimeSpan.FromMilliseconds(700)));
                    break;
                case "read":
                {
                    var value = await connection.ReadAsync(CharUuid(parts[1]));
                    Console.WriteLine($"  {parts[1]} = {(value is null ? "—" : Convert.ToHexString(value))}");
                    break;
                }
                case "write":
                    Console.WriteLine($"  write {parts[1]} {hex}");
                    await connection.WriteAsync(CharUuid(parts[1]), Convert.FromHexString(hex));
                    Print("note", Collect(TimeSpan.FromMilliseconds(900)));
                    break;
                case "wait":
                    Print("note", Collect(TimeSpan.FromMilliseconds(int.Parse(parts[1], CultureInfo.InvariantCulture))));
                    break;
            }
        }

        break;
    }

    default:
        Console.Error.WriteLine("modes: sweep | chars | listen | send | script");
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

static void Print(string label, List<(DateTime At, Guid Uuid, byte[] Value)> items) =>
    Console.WriteLine($"  {label}: " + (items.Count == 0 ? "—" : string.Join("  ", items.Select(Describe))));

static Guid CharUuid(string shortId) => Guid.Parse($"0000{shortId.PadLeft(4, '0')}-0000-1000-8000-00805f9b34fb");

static string Label(Guid uuid) => uuid.ToString("D")[4..8];

static byte ParseByte(string text) =>
    byte.Parse(text.StartsWith("0x", StringComparison.OrdinalIgnoreCase) ? text[2..] : text, NumberStyles.HexNumber);

static async Task<IBluetoothDeviceConnection> ConnectAsync(WindowsBluetoothTransport transport)
{
    var match = Environment.GetEnvironmentVariable("QCY_MATCH");
    bool Accept(string? name) => string.IsNullOrEmpty(match) || (name?.Contains(match, StringComparison.OrdinalIgnoreCase) ?? false);

    var saved = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "QcyControl", "device.txt");
    if (File.Exists(saved) && ulong.TryParse(File.ReadAllText(saved).Trim(), NumberStyles.HexNumber, null, out var address))
    {
        try
        {
            var c = await transport.ConnectAsync(new BluetoothDeviceInfo(
                "saved", "QCY", address, address, null, 0, short.MinValue, 0, 0, 0, false, false, false, DateTimeOffset.UtcNow));
            if (Accept(c.Name)) return c;
            Console.WriteLine($"Skipping {c.Name} (QCY_MATCH={match})");
            await c.DisposeAsync();
        }
        catch
        {
            // fall through to scanning
        }
    }

    Console.WriteLine("Scanning…");
    foreach (var device in await transport.ScanForQcyDevicesAsync(TimeSpan.FromSeconds(10)))
    {
        if (!Accept(device.Name)) continue;
        try
        {
            var c = await transport.ConnectAsync(device);
            if (Accept(c.Name)) return c;
            await c.DisposeAsync();
        }
        catch
        {
            // try the next one
        }
    }
    throw new InvalidOperationException("No matching QCY earbuds found.");
}
