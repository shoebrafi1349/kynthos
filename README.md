<p align="center"><img src="docs/images/icon.png" width="120" alt="The Kynthos icon"></p>

<h1 align="center">Kynthos</h1>

<p align="center"><b>Play your PC games on your phone and TV, from one library, with a console-style home screen for the TV.</b><br>
Free and open source. Windows, Android, Android TV and Google TV.</p>

<p align="center"><a href="../../releases/latest"><b>Download</b></a> · <a href="docs/setup.md"><b>Setup guide</b></a> · <a href="../../issues"><b>Report a problem</b></a></p>

![Play on the PC](docs/images/pc-play.jpg)

Kynthos is three apps that work together:

| App | What it is |
|---|---|
| **Kynthos for PC** | Keeps your game library, sets up the streaming host for you, and lets your phone and TV wake, start and control the PC |
| **Kynthos for phone** | Your games with their own art, one tap to play, touch controls, and the phone as a remote for the TV |
| **Kynthos for TV** | A home screen for the living room: your games, your TV apps, a screensaver and alarms |

## Download

Get version 1.0 from the [releases page](../../releases/latest):

| File | For |
|---|---|
| `Kynthos-1.0.0-windows-setup.exe` | Windows 10 (1809 or newer) or 11, 64-bit |
| `kynthos-phone-arm64-v8a-...apk` | Almost every Android phone |
| `kynthos-phone-armeabi-v7a-...apk` | Older 32-bit phones |
| `kynthos-tv-armeabi-v7a-...apk` | Most Android TV and Google TV devices |
| `kynthos-tv-arm64-v8a-...apk` | 64-bit TV devices |

Then follow the **[setup guide](docs/setup.md)**. Windows shows an "unknown publisher" warning because the installer is
not signed with a paid certificate; `SHA256SUMS.txt` on the release page lets you check your download.

## Phone

| Play | TV remote | Colours and icon |
|---|---|---|
| ![Play](docs/images/phone-play.jpg) | ![TV remote](docs/images/phone-tv.jpg) | ![Colours and icon](docs/images/phone-look.jpg) |

- Carry on with the game you played last, or browse the library from recent or from A to Z.
- A stream panel shows how the connection is doing, sets the quality and offers to fix a bad stream.
- Quality is remembered per network and per game. If the first start fails, the app tries once more by itself.
- Touch controls and extra keyboard keys that you can place yourself, controllers, and mouse modes.
- The TV remote on your phone: buttons, volume, mute, and typing into the TV.
- Home-screen widgets, and eight two-colour looks with matching icons.

## TV

![The Games home on the TV](docs/images/tv-games.jpg)

| Alarm | Colours and icon |
|---|---|
| ![Alarm](docs/images/tv-alarm.jpg) | ![Colours and icon](docs/images/tv-look.jpg) |

- Two homes to choose from: a calm Family home and a Games home with big art.
- Drawings, notes and photos sent from the phone, a screensaver, and alarms.
- A quick panel for picture, sound, inputs and the PC.
- Made for a normal TV remote or a controller.

## PC

![A game on the PC](docs/images/pc-game.jpg)

| Playtime | Lights |
|---|---|
| ![Playtime](docs/images/pc-playtime.jpg) | ![Lights](docs/images/pc-lights.jpg) |

- One library: finds games from Steam, Epic, GOG, HoYoPlay or a folder, and you confirm each one.
- Setup checks the PC, installs the streaming host ([Vibepollo](https://github.com/Nonary/Vibepollo)) and links it.
- Covers, banners and logos from SteamGridDB, with your own free key.
- Save keeper keeps the last 10 saves of each game. Guest pass lets a friend play until midnight on your home Wi-Fi.
- Playtime, a health page with Fix buttons, and lights through OpenRGB.
- Wake and unlock (off until you turn it on): a phone that you allow can wake the PC and sign you in.

## Safe by default

- Nothing listens on the open internet. The apps talk on your home network, or away from home through
  [Tailscale](https://tailscale.com).
- A new device gets in only when you press **Allow** on the PC, and can be removed at any time.
- Passwords and keys stay in the Windows credential store. There are no accounts, ads or tracking.

## Good to know

- This is a first release, made and tested on a small number of devices.
- A paired phone can control the PC while it streams. Only allow devices that you trust.
- The phone and TV apps still use OpenSSL 1.1.1 for encrypting the stream. An update to a newer version is planned.

## Build it yourself

```
git clone --recurse-submodules https://github.com/shoebrafi1349/kynthos
```

- **Phone and TV** (`android/`): JDK 17, Python 3, Android SDK 36 and NDK 27.0.12077973. Then
  `./gradlew assembleNonRoot_gamePhoneDebug assembleNonRoot_gameTvDebug -Pkynthos.public=true`. These are the normal,
  non-debuggable builds; without your own `kynthos-signing.properties` they are signed with your local debug key.
- **PC** (`pc/`): Windows, Node.js LTS, stable Rust with the MSVC build tools, and the .NET SDK. Run
  `fan-helper/build.ps1` once, then `npm install` and `npx tauri build`.

## Credits and licence

Kynthos builds on the work of others, and would not exist without them:

- The phone and TV apps are a changed version of [Artemis](https://github.com/ClassicOldSong/moonlight-android) by
  ClassicOldSong, which is based on [Moonlight for Android](https://github.com/moonlight-stream/moonlight-android).
- The PC app is a changed version of [Fit-Launcher](https://github.com/CarrotRub/Fit-Launcher) by CarrotRub. It has no
  game downloads: it only works with games you already have.
- The streaming host is [Vibepollo](https://github.com/Nonary/Vibepollo), from the
  [Apollo](https://github.com/ClassicOldSong/Apollo) and [Sunshine](https://github.com/LizardByte/Sunshine) family. It is
  a separate program.

Kynthos is free software under the **GNU General Public License v3.0**. See [LICENSE](LICENSE) and the third-party
notices for [phone and TV](android/THIRD-PARTY-NOTICES.md) and [PC](pc/THIRD-PARTY-NOTICES.md). Kynthos is not made by
or affiliated with any of these projects, Valve, Google or any game publisher. Game names and art belong to their owners.

If you like it, you can support it in the apps under Settings, **Support Kynthos**.

<sub>AI was used in the creation of this project.</sub>
