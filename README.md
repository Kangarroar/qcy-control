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
| `0x10` | Sleep mode | write `01` on / `02` off, off reads `00`. Turns touch controls off (user-confirmed) |
| `0x2A` | Wind detection | no response (unsupported) |
| `0x23` / `0x24` | LDAC / multipoint | write `01` on / `02` off, off reads `00`. No ack: the buds restart (~10 s) to apply |
| `000B` char | EQ preset? | stores any 1–11 bytes verbatim, no ack, `0x22` unchanged. Audible effect untested |
| `0x22` | EQ curve | `preset(1) master(i16) bands×20`, band = freq u16, gain i16/100, Q u16/100, type (`04` shelf?, `FF` unused). Full 143-byte write is stored exactly. **A short write clears the band type bytes** |
| `000D` / `0x2B` | Touch controls | key/action pairs, read via both, **written via `000D` only** (`0x2B` writes are ignored). Applies immediately (an early probe test suggested a case cycle was needed; the user saw otherwise). Keys: `01`/`02` L/R single, `03`/`04` L/R double, `05`/`06` L/R triple (`07`/`08` unknown, all checked by tapping). Actions: `00` none, `01` play/pause, `02` prev, `03` next, `04` assistant, `05`/`06` vol±, `07` game, `0B` cycle noise mode (adaptive ANC, off, transparency). Long press is not in this map: on the Pro, left = game mode, right = noise mode. Write the full map back with only one byte changed |
| `0x18` / `0x19` | Name / model | ASCII "QCY MeloBuds Pro" / "WQ00" |
| `0x16`, `0x1F`, `0x04`, `0x08`, `0x28` | unknown | `0x16 = 32`, `0x1F = 05 00`, `0x04 = 02`, `0x08 = 50 50 0F`; `0x28 = 01` arrives ~2 s after every noise-mode switch (touch or app). Game mode changed by touch notifies `09` |

The cached `1002` value is the buds' startup state dump and lists what they report: `2C 08 09 17 10 16 04 23 24 1F 1D 19`.

Default curve read from preset 1: 30 Hz shelf 0 dB, 220 Hz −8, 900 Hz −2, 2.8 kHz +4, 5.3 kHz −3, 12 kHz +3.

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

`tools/Qcy.Probe`: `sweep` (read-only opcode scan), `chars`, `listen`, `send <op> <hex>`, `script <file>` (many steps over one connection:
`send`, `query`, `read <char>`, `write <char> <hex>`, `wait <ms>`). Set `QCY_MATCH=MeloBuds` to skip other QCY devices.
Close the app first; only one program can hold the link.
