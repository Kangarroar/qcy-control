# QCY Control

A small Windows and Android controller for QCY earbuds, as a replacement for the official app.
Tested on the **QCY MeloBuds Pro** (firmware 2.0.6).

![Windows](docs/screenshots/windows.png)

<p>
  <img src="docs/screenshots/android-1.png" width="270" alt="Android, noise control">
  <img src="docs/screenshots/android-2.png" width="270" alt="Android, touch and settings">
</p>

## Features

- Battery for each bud and the case
- Noise control: off, ANC (adaptive, indoor, commute, noisy, wind, with strength), transparency
- Touch controls: single, double and triple tap for each bud
- Game mode, wear detection, sleep mode (touch off), multipoint, LDAC, prompt volume
- Only controls the buds while they play on that device, unless "Control from any device" is on

## Build

Windows (WinUI 3, .NET 10, Windows 10 2004 or later):

```powershell
dotnet build QcyControl.slnx -c Release
.\src\Qcy.WinUI\bin\Release\net10.0-windows10.0.26100.0\win-x64\QcyControl.exe
```

Android (Android 12 or later):

```powershell
cd android
.\gradlew.bat assembleDebug
# android\app\build\outputs\apk\debug\app-debug.apk
```

Or open `android/` in Android Studio. The app only asks for "Nearby devices" and uses Bluetooth only while it is on screen.

## Layout

| Path | What |
|---|---|
| `src/Qcy.Core` | Protocol and device client (platform-neutral) |
| `src/Qcy.WinBle` | Windows Bluetooth LE transport |
| `src/Qcy.WinUI` | Windows app |
| `android/` | Android app (Kotlin, Jetpack Compose, Material 3) |
| `tools/Qcy.Probe` | Command-line protocol probe |

Protocol notes for the MeloBuds Pro are in [docs/PROTOCOL.md](docs/PROTOCOL.md).

## Credits

Built on the protocol research and core code of [OpenQCY-Desktop](https://github.com/GiorgioRafael/OpenQCY-Desktop)
by GiorgioRafael (MIT, see `THIRD-PARTY-LICENSE-OpenQCY.txt`). `Qcy.Core` started from that code; the apps, MeloBuds Pro
support and the extra settings were written here.
