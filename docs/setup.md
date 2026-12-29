# Set up Kynthos

Kynthos lets you play the games on your Windows PC from your Android phone and your Android TV, and turns the TV into a
game console style home screen. It has three parts:

| Part | What it does | Where |
|---|---|---|
| **Kynthos for PC** | Keeps your game library, runs the streaming engine (Vibepollo), lets your phone and TV control the PC | Your Windows 10 or 11 PC |
| **Kynthos for Android** | Play your games on the phone, use the phone as a TV remote | Your Android phone (Android 5.0 or newer) |
| **Kynthos on the TV** | The same app: a TV home screen, play games on the big screen | Android TV or Google TV |

You need: a Windows PC with an NVIDIA, AMD or Intel graphics chip that can encode video, the phone (and TV) on the same
home network as the PC for the first pairing, and about 20 minutes.

## 1. The PC

1. Download `Kynthos-1.0.1-windows-setup.exe` from the [latest release](../../../releases/latest) and run it. Windows may
   show a blue "unknown publisher" warning, because the installer is not signed with a paid certificate. Choose **More
   info**, then **Run anyway**. You can compare the file with `SHA256SUMS.txt` on the release page first.
2. Kynthos opens its setup. Follow it; it does the hard parts for you:
   - checks your PC (graphics, Windows version, network),
   - downloads the streaming engine **Vibepollo**, checks it is the genuine file, and installs it (Windows asks once:
     click **Yes**),
   - creates the engine's login for you (you never need its password),
   - finds your games (Steam and others) and lets you add more by hand.
3. Leave Kynthos for PC running. It starts with Windows and sits in the tray.

**Can my PC be woken from the phone?** Setup checks this and tells you. Many laptops cannot wake from the network
while asleep. If yours cannot, keep it awake while you want to play, or switch it on yourself.

## 2. The phone

1. On the phone, download the phone APK (`kynthos-phone-arm64-v8a-...apk` fits almost every phone) from the [latest release](../../../releases/latest) and open it. Android asks
   to allow installs from your browser: allow it, then **Install**.
2. Open Kynthos. It looks for your PC on the home network. Tap your PC.
3. On the PC, setup shows a 6 digit code and a QR code. Setup already finished? Open **Devices** and press
   **Add a phone or TV** to see them. Type the code on the phone, or tap **Scan the QR code**.
4. Both screens now show the same new number. Check it, then press **Allow** on the PC within two minutes. Done: your
   games appear on the Play tab.

The phone says it took too long? Get a new code on the PC and try again.

Cannot find the PC? Check both are on the same Wi-Fi, then type the PC's address (Kynthos for PC shows it under
Settings, Devices).

## 3. The TV (optional)

The TV tab appears on the phone once a TV is connected.

1. Install the TV app: on the TV, install **Downloader** (by AFTVnews) from the Play Store, open it, type the release
   address and install the TV APK. Or install it from the PC with adb (`adb install <file>.apk`).
2. Open Kynthos on the TV and pair it with the PC the same way as the phone.
3. Let Kynthos see the remote's Home button: TV **Settings > Accessibility > Kynthos Home key > On**.
   If Android says the setting is restricted (Android 13 and newer, for apps not installed from the Play Store), open
   **Settings > Apps > Kynthos > three dots > Allow restricted settings** first, then switch it on.
4. Make Kynthos your home screen: when you press Home, pick **Kynthos** and **Always**. Google TV does not offer this
   choice; there, follow "Google TV home screen" below.
5. Pair the phone as a remote: on the phone, Home tab, **Connect your TV**.

### Google TV home screen

Google TV keeps its own home unless it is switched off. This needs adb from a PC (Developer options > USB or
Wireless debugging on the TV):

```
adb connect <tv-address>
adb shell pm disable-user --user 0 com.google.android.apps.tv.launcherx
```

To undo it: `adb shell pm enable --user 0 com.google.android.apps.tv.launcherx`.

## 4. Playing away from home (optional)

Kynthos uses **Tailscale**, a free private network between your own devices.

1. Install Tailscale on the PC and on the phone (and sign in with the same account on both).
2. That's it. Away from home, Kynthos reaches your PC through Tailscale by itself. The picture quality adjusts to your
   connection.

If the PC is asleep while you are away, Kynthos cannot wake it (see section 1).

## 5. Game pictures (optional)

Kynthos shows each game's cover, banner and logo from **SteamGridDB**. Make a free account at steamgriddb.com, copy your
API key (Preferences > API), and paste it in Kynthos for PC under Settings, Art.

## Something wrong?

| Problem | Try |
|---|---|
| The phone cannot find the PC | Same Wi-Fi? PC not on a "Public" network in Windows? Type the address by hand. |
| A game will not start ("not allowed") | Kynthos for PC, Settings, Devices: check the phone is listed and allowed. Pair again. |
| The picture stutters | In the stream, open the panel and tap **Fix my stream**. On Wi-Fi, use 5 GHz. |
| The TV Home button does not open Kynthos | Turn the Kynthos Home key accessibility service off and on again after an update. |

Still stuck? Open an issue on GitHub with your Windows version, phone model and what you see.
