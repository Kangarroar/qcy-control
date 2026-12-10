# QCY Control

Minimal Windows controller for QCY earbuds (tested: **QCY MeloBuds Pro**, firmware 2.0.6), replacing the official app.

Protocol and Bluetooth code are adapted from [OpenQCY-Desktop](https://github.com/GiorgioRafael/OpenQCY-Desktop) (MIT, see `THIRD-PARTY-LICENSE-OpenQCY.txt`), patched to recognise the MeloBuds Pro (vendor ID `19786`).

## Layout

| Project | What |
|---|---|
| `src/Qcy.Core` | Packet framing, commands, device client. Platform-neutral (`net10.0`), meant to be reused by the Android app. |
| `src/Qcy.WinBle` | Windows BLE transport (advertisement scan, GATT service `A001`). |
| `src/Qcy.App` | WPF UI. |

## Build / run

```powershell
dotnet build QcyControl.slnx -c Release
.\src\Qcy.App\bin\Release\net10.0-windows10.0.26100.0\QcyControl.exe
```

## Local files

- `%LOCALAPPDATA%\QcyControl\device.txt`: last control address (fast reconnect)
- `%LOCALAPPDATA%\QcyControl\trace.log`: raw tx/rx hex of every command, for protocol work

## MeloBuds Pro protocol notes (verified)

| Opcode | Feature | Notes |
|---|---|---|
| `0x17` | Noise control | Adaptive ANC write `01 05 00` confirmed. Off reads `02 00 00`, transparency reads `03 01 04` |
| `0x2C` | Wear detection | 4-byte form `state music anc tone` |
| `0x09` | Game mode | `01` on / `02` off |
| `0x1D` | Prompt volume | read and write `value max` (max 15); a 1-byte write is ignored |
| `0x14` | Auto power-off | `FFFF` = never |
| `0x2A` | Wind detection | no response (unsupported) |
| `0x23`/`0x24` | LDAC / multipoint | reply `00`: probably unsupported |
| `000B` char | EQ preset | present (unlike N70); preset names not mapped yet |
