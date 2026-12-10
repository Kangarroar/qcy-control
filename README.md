# QCY Control

Minimal Windows and Android controller for QCY earbuds (tested: **QCY MeloBuds Pro**, firmware 2.0.6), replacing the official app.

Protocol and Bluetooth code are adapted from [OpenQCY-Desktop](https://github.com/GiorgioRafael/OpenQCY-Desktop) (MIT, see `THIRD-PARTY-LICENSE-OpenQCY.txt`), patched to recognise the MeloBuds Pro (vendor ID `19786`).

## Layout

| Project | What |
|---|---|
| `src/Qcy.Core` | Packet framing, commands, device client. Platform-neutral (`net10.0`). |
| `src/Qcy.WinBle` | Windows BLE transport (advertisement scan, GATT service `A001`). |
| `src/Qcy.App` | WPF UI. |
| `tools/Qcy.Probe` | Raw protocol probe (Windows). |
| `android/` | Android app: Kotlin, Jetpack Compose, Material3. Own Kotlin port of the protocol (`protocol/Protocol.kt`). |

## Build / run

```powershell
dotnet build QcyControl.slnx -c Release
.\src\Qcy.App\bin\Release\net10.0-windows10.0.26100.0\QcyControl.exe
```

## Android

```powershell
cd android
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
.\gradlew.bat assembleDebug
# -> android\app\build\outputs\apk\debug\app-debug.apk
```

Or open `android/` in Android Studio. Android 12+ (minSdk 31); asks only for "Nearby devices" (no location).

Battery: Bluetooth is used only while the app is on screen. It connects in `onStart` and disconnects in `onStop`;
there is no background service, scan or wakeup. While open it polls battery once a minute.

Connecting: Android reaches GATT through the advertising address (the control address times out), and that
address has differed between sessions, so the app scans each time (it stops as soon as the buds answer)
instead of saving one. Tested on a Galaxy S24 FE (Android 17).

Debug builds can render sample state without earbuds:
`adb shell am start -n app.qcycontrol/.MainActivity --ez demo true`

## Local files (Windows)

- `%LOCALAPPDATA%\QcyControl\device.txt`: last control address (fast reconnect)
- `%LOCALAPPDATA%\QcyControl\trace.log`: raw tx/rx hex of every command, for protocol work

## MeloBuds Pro protocol notes (verified)

| Opcode | Feature | Notes |
|---|---|---|
| `0x17` | Noise control | `mode scene level`; values out of range are reset to 0 by the buds. See below |
| `0x2C` | Wear detection | 4-byte form `state music anc tone` |
| `0x09` | Game mode | `01` on / `02` off |
| `0x1D` | Prompt volume | read and write `value max` (max 15); a 1-byte write is ignored |
| `0x14` | Auto power-off | `FFFF` = never |
| `0x2A` | Wind detection | no response (unsupported) |
| `0x23`/`0x24` | LDAC / multipoint | reply `00`: probably unsupported |
| `000B` char | EQ preset | present (unlike N70); preset names not mapped yet |
| `0x22` | EQ curve | parametric bands: freq u16, gain i16/100, Q u16/100, type (`FF` = unused) |
| `0x2B` / `000D` | Touch controls | key→action byte pairs; action names not mapped yet |
| `0x18` / `0x19` | Name / model | ASCII "QCY MeloBuds Pro" / "WQ00" |
| `0x16`, `0x1F`, `0x04`, `0x08`, `0x28` | unknown | `0x28 = 01` appears during noise-mode switches |

### Noise control (`0x17`), verified by readback

| Mode | Bytes | Levels accepted |
|---|---|---|
| Off | `02 00 00` | none |
| ANC adaptive | `01 05 00` | fixed `00` |
| ANC indoor / commuting / noisy | `01 01..03 LL` | `00`–`03` |
| ANC anti-wind | `01 04 00` | not tested beyond `00` |
| Transparency (sub `00` or `01`) | `03 0S LL` | `00`–`06` |
| Transparency (sub `02`) | `03 02 00` | none |

The meaning of transparency sub-modes `00`/`01`/`02` is still unknown (listen test or official-app capture needed).

### Probe tool

`tools/Qcy.Probe`: `sweep` (read-only opcode scan), `chars`, `listen`, `send <op> <hex>`. Close the app first; only one program can hold the link.
