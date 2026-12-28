# Kynthos sign-in part (Wake and unlock)

Opt-in. The owner's paired phone wakes the PC, and Kynthos, which is still running in the locked session, asks the
Windows sign-in screen to unlock that same session once.

**Status: installed on a real PC 2026-12-23. First real unlock from a phone worked (`signed_in`, open tries back to 0).**

| Folder | What it makes | For |
|---|---|---|
| `core` | library `kynthos_signin_core` | rules, pipe, and `client` (`send_pass()`, `status()`) for the Kynthos app |
| `provider` | `kynthos_signin.dll` | the tile on the sign-in screen (a Windows credential provider) |
| `wake` | `kynthos-wake.exe` | the power-on service: an allowed phone can do the first sign-in after a start |
| `setup` | `kynthos-signin-setup.exe` | install, remove, status, power-on, power-off |

The app should use `core` without the `secret` feature. Then it has no code that can read the password.

## Build and test

Run cargo **in this folder**, so `.cargo/config.toml` builds the C runtime in. A release build from elsewhere stops
with an error.

```
cargo test --workspace --all-features
cargo clippy --workspace --all-targets --all-features -- -D warnings

cargo build --release -p kynthos_signin           # 1. target/release/kynthos_signin.dll
cargo build --release -p kynthos-wake             # 2. target/release/kynthos-wake.exe
cargo build --release -p kynthos-signin-setup     # 3. target/release/kynthos-signin-setup.exe, with both inside
```

The order matters. The setup program carries the DLL inside, so only the `.exe` has to be shipped. Its build stops
with a clear message when the DLL is missing or older than its source. `KYNTHOS_SIGNIN_DLL` can name another file. A
debug build has no DLL inside and refuses to install.

Never start `kynthos-signin-setup.exe` as a test. The tests install nothing. They make named pipes with test names, temporary files, and one short-lived key below
`HKEY_CURRENT_USER\Software`.

**Careful:** in a terminal that already has administrator rights, `install` and `remove` start at once, without a
question from Windows.

## How it works

This is the way for a PC that is already signed in. The first sign-in is below, under "Power-on service".

1. While the PC is locked, LogonUI (the Windows sign-in screen) loads the DLL. It offers **no tile**.
2. The DLL listens on `\\.\pipe\Kynthos.SignIn.v1.<session number>`. Only SYSTEM and the one set-up user can open it,
   and not from another PC.
3. Kynthos calls `client::send_pass()`: one JSON line with a version, a random 256-bit number and an expiry time.
4. The DLL checks the user, the Windows session and the program path of the caller, that the pass is new, and that it
   is not too old. A pass lives 120 seconds at most, counted by the DLL on a clock that nobody can set back.
5. The DLL shows one tile and asks LogonUI to use it right away. The pass is used up at that moment. The password is
   read from the protected store, sealed with `CredProtect`, and handed to Windows.
6. If Windows refuses, the tile goes away and the reason is written down. There is **no second try** until LogonUI
   starts again. After a wrong or expired password there is none at all until `install` was run again. So a changed
   password costs one failed sign-in, not a locked account.
7. Before the password is handed over, an "open try" is written to the registry. Without that note nothing is handed
   over. "It worked" wipes it. Three open tries within a day pause the feature until a day after the last one, or until
   `install` is run again. So a crash, or a result that never comes, cannot add up to a locked account either: Windows
   11 locks after 10 wrong tries in 10 minutes by default. (A PC with a stricter lock-out rule of 3 or less is not
   covered.) An unlock seen afterwards is not taken as "it worked", because it may have been the PIN.

After a cold start or a restart Kynthos is not running yet, so there is no pass, and the normal lock screen stays, unless
the power-on service is set up.

### Power-on service (comes with the PC app since 2026-12-23, not turned on yet, never tried on a real start)

Off until the owner turns on "Also after power-on" for a phone. Then `power-on` installs the Windows service `KynthosWake`:

1. It starts with Windows as `NT SERVICE\KynthosWake`, an account with few rights. It never sees the password.
2. Until somebody signs in it answers phones on the port of Kynthos: with TLS on private home addresses, and on the
   Tailscale address when "also away" is on. It knows the unlock routes, `/hello` and `/status`, nothing else.
3. A phone needs its token **and** a fresh fingerprint signature over a one-time challenge, as in Kynthos. Five wrong
   signatures stop that phone, also after a restart, until the owner sets the list again.
4. It hands the sign-in part a pass. The DLL takes it only from this service account, from the installed path, from
   session 0, and only while **nobody** is signed in on that screen. All limits above (one try, three open tries) stay.
5. About five seconds after the first sign-in it stops and leaves the port to Kynthos. Its account may not ask Windows who
   is signed in (seen 2026-12-24), so it goes by the sign-in message Windows sends to services, and by Kynthos answering
   on this PC. For the first 30 seconds, and when it was started later than the PC, it says "still starting".
   After a restart Windows can sign the owner in by itself and lock the screen: then Kynthos does the unlocking.
6. It writes sign-ins, failures and refused proofs to `wake\log\events.json`. Kynthos shows them under Recent activity.

`power-on` also renews the DLL, because one from before this service refuses it.

Setup refuses while Windows Fast startup is on: a "shut down" PC would then come back with the stopped service.

The list of phones is copied by the setup program with administrator rights. Kynthos passes it in a file whose SHA-256 is on
the command line, and the setup program shows the phone names and check numbers in its own window before it saves them. A phone or key that was
not on the list before is marked NEW. The number has 20 digits, so nobody can search for another key with the same one.

A phone that Kynthos itself stopped after wrong proofs stays on this list until the owner removes it: the page says so.
Taking a phone away always works: without a home network or certificate the whole service goes.

What this weakens: without it, a PC that was switched off needs the PIN or password. With it, an allowed phone and its
owner's fingerprint are enough. The TLS key of Kynthos is also kept in `wake\trust.json`, readable for administrators,
SYSTEM and the service.

### For the Kynthos app

- `send_pass()` waits up to 10 seconds for the sign-in screen, so call it away from the UI thread.
- `Ok` means "pass taken", not "unlocked". Watch for the session unlock event, or read `last_result` in `status()`.
- When the lock screen picture comes back, Windows can start its providers again, and a waiting pass is wiped. Let
  the **person** ask again. Do not send passes in a loop.
- A pass counts only if Kynthos runs in the locked session, as the set-up user, from the set-up path. After Kynthos moves
  to another folder, run `install` again.
- Before asking for administrator rights, call `check_app_folder(path of Kynthos.exe)`. It says in plain words when
  Kynthos is installed in a place others can change. `install` refuses such a place too.
- `install` shows a password window. The program is a console program, so start it with a hidden console, and check
  that the password window still shows.

## Setup program

```
kynthos-signin-setup install --user-sid <SID> --app <full path of Kynthos.exe>
kynthos-signin-setup remove
kynthos-signin-setup power-on --from <list> --sha256 <of the list>
kynthos-signin-setup power-off
kynthos-signin-setup status
```

`status` prints JSON and needs no administrator rights: `installed`, `partial`, `password_stored`,
`needs_new_password`, `open_attempts`, `version`, `app`, `last_result`, `last_result_at_unix_ms`, `power_on` (what is on the power-on list). Without administrator rights
`password_stored` is what setup wrote down. With them the store itself is checked.

| Exit code | Meaning |
|---|---|
| 0 | done |
| 1 | something unexpected, nothing was changed |
| 2 | wrong command line, or Kynthos is not at that path |
| 3 | needs administrator rights |
| 4 | cancelled in the password window or the power-on question |
| 5 | wrong password three times |
| 6 | account not supported (Microsoft, work, school or network account) |
| 7 | Windows does not let the account sign in (locked, disabled, expired) |
| 8 | failed, and everything was removed again |
| 9 | something is left on the PC, the text says what |
| 10 | other accounts or programs can change the folder of Kynthos, the text names the folder |
| 11 | Windows Fast startup is on, so the power-on service would not start again |

**Where Kynthos may be.** `Kynthos.exe`, its folder and every folder above it may only be owned and changed by SYSTEM,
Administrators, TrustedInstaller and the set-up user. For the folders above, only rights that could swap a folder
count (delete, delete inside, change permissions, change owner), so a normal `C:\` passes. Links are resolved first.
Setup never changes permissions. Other files beside `Kynthos.exe` are not checked one by one, only what the folder
hands down to them. **Today's `C:\Software\Kynthos` on the test PC is refused**, because `C:\Software` is open to every
signed-in user. Kynthos has to move first, for example to Program Files.

If `install` fails half way it removes everything, also an older working installation.

Microsoft accounts are refused. Packing them the right way was not proven, and a guess would cost failed sign-ins.

## What it puts on the PC

| What | Where |
|---|---|
| DLL | `%ProgramFiles%\Kynthos\signin\kynthos_signin.dll` (users can only read) |
| Settings | `HKLM\SOFTWARE\KynthosSignIn`: `UserSid`, `AppPath`, `DllPath`, `Version`, `PasswordStored`, `ServicePath`, `PowerOnList` (users can only read) |
| Last result | `HKLM\SOFTWARE\KynthosSignIn\State`: `LastResult`, `LastResultAtUnixMs`, `PasswordRejected`, `OpenAttempts` |
| COM class | `HKLM\SOFTWARE\Classes\CLSID\{D675740A-E33D-4622-AE26-2439286B820A}` |
| Sign-in screen entry | `HKLM\SOFTWARE\Microsoft\Windows\CurrentVersion\Authentication\Credential Providers\{D675740A-E33D-4622-AE26-2439286B820A}` |
| Password | LSA secret `L$KynthosSignIn` |

Only while the power-on service is set up:

| What | Where |
|---|---|
| Service | `KynthosWake` |
| Its files | `%ProgramFiles%\Kynthos\wake`: `kynthos-wake.exe`, `trust.json`, `state\`, `log\` (normal users can only read the log) |
| Firewall | rules named "Kynthos after power-on" |
| Tailscale | "run unattended", only with "also away", and put back if setup turned it on |

No scheduled task, no credential provider filter. `remove` takes all of it away. A DLL that is still
loaded is renamed at once and deleted at the next restart.

## If sign-in ever misbehaves

The PIN and password tiles are never touched, so first just use them. Then `kynthos-signin-setup remove`.

If the sign-in screen itself is broken:

1. On the sign-in screen hold **Shift** and choose Power > **Restart**. (Or switch the PC off during start three
   times.) Then Troubleshoot > Advanced options > Startup Settings > Restart > **4** (Safe Mode).
2. Sign in with the **password**. The PIN may not work in Safe Mode. In Safe Mode the sign-in screen loads only the
   built-in password provider [1].
3. Open `regedit` and delete this one key:

   `HKEY_LOCAL_MACHINE\SOFTWARE\Microsoft\Windows\CurrentVersion\Authentication\Credential Providers\{D675740A-E33D-4622-AE26-2439286B820A}`

   Or, in a terminal with administrator rights:

   `reg delete "HKLM\SOFTWARE\Microsoft\Windows\CurrentVersion\Authentication\Credential Providers\{D675740A-E33D-4622-AE26-2439286B820A}" /f`

4. Restart normally. Windows does not load the DLL any more. Then run `kynthos-signin-setup remove` for the rest.

Instead of deleting the key, a DWORD value `Disabled` = `1` in it switches the provider off [1].

## Threat model

It protects against:

- **Somebody on the network.** The pipe refuses other PCs. Whether the phone may ask is decided by Kynthos.
- **Other users of the PC.** They cannot open the pipe, read the password or change the settings. This is only true
  because `install` insists on a protected folder for Kynthos. In an open folder they could swap `Kynthos.exe` and wait
  until the owner starts it. Somebody who opens the folder up **after** `install` takes this protection away: it is
  not checked again.
- **An old or copied pass.** It works once, for 120 seconds at most.
- **A fake sign-in screen.** The client only talks to a pipe that belongs to SYSTEM. A pass holds no secret anyway.
- **A locked account.** See steps 6 and 7 above.
- **A stolen or restarted PC.** After a start there is no pass, unless the power-on service is set up. Then an allowed phone
  with its owner's fingerprint can open it too, at home, or anywhere with "also away". But see the last points below.

It does **not** protect against:

- **Another program that runs as the same user.** It could ask for an unlock of that user's own session, which was
  already signed in. The program check is a speed bump, not a wall: such a program can change a running Kynthos. It can
  already read everything in the session.
  What it gains is that somebody **at the PC** gets past the lock screen.
- **An administrator or SYSTEM.** They can read an LSA secret in clear text. That is new: before, the password itself
  was not stored. If the same password is used elsewhere, that matters.
- **Somebody with the disk.** Without BitLocker the LSA secret can be taken from the disk offline.
- **A changed setup file.** The DLL is inside the setup program, so there is no loose DLL to swap. The setup program
  itself runs with administrator rights once the owner says yes. If it lies in a folder normal programs can write to,
  one of them could swap it before that. Ship it in a protected folder.
- **Somebody who blocks the feature.** Any program on the PC, of any user, can take the pipe name before the sign-in
  screen does. Then unlocking from the phone does not work. Nothing leaks: Kynthos sees that the pipe does not belong to
  SYSTEM and sends nothing, and PIN and password work as always.
- **A lost phone** whose fingerprint check is broken. Remove the phone in Kynthos, or run `remove`.

Memory: every copy of the password in our code is overwritten after use. The last copy, sealed by `CredProtect`,
belongs to LogonUI. The Windows password window works with its own copies.

## Is the DLL loaded while the lock screen picture is still up?

**Loaded: very likely yes. Unlocking by itself while the picture is up: not confirmed. Test it first.**

- A trace on Microsoft Q&A shows LogonUI starting when the PC is locked, and asking its credential providers 0.17
  seconds later. The same LogonUI starts them again when the picture ("curtain") comes back [2]. So the providers live
  behind the picture and do not wait for it to go. This is a user's trace, not Microsoft documentation.
- An old question on Microsoft's forum reports the same: the tile of a provider is already selected while the picture
  still covers it [3].
- Dennis Babkin's description of the call order has a display state for "the curtain is down over the tiles" [4]. That
  also only makes sense when the provider is loaded.
- The documented way to sign in by itself is what we do: `CredentialsChanged`, then `GetCredentialCount` with a
  default tile and `pbAutoLogonWithDefault` [5][6]. A moderator on Microsoft Q&A describes the same flow for an
  unlock started from outside [7].
- **No Microsoft page was found that says whether LogonUI acts on this while the picture is up.**

If it does not unlock under the picture, Kynthos must do this, in this order:

1. Keep it simple: the pass stays valid for up to 120 seconds, so the unlock should happen as soon as somebody
   presses a key. The phone can say "Press any key on the PC".
2. For a PC nobody sits at, for example for streaming: offer the owner the Windows setting that takes the picture
   away, `NoLockScreen` = `1` in `HKLM\SOFTWARE\Policies\Microsoft\Windows\Personalization` [8]. Microsoft lists it for
   Enterprise and Education. Whether Windows 11 Home follows it is **unverified**. It must be the owner's choice.
3. Do not send key presses from Kynthos. Windows keeps normal programs away from the sign-in screen, on purpose [7].

## Unverified until the first real test

- LogonUI loads the DLL and takes the packed sign-in. The layout follows Microsoft's sample, but only our own tests
  have read it.
- Unlocking while the lock screen picture is up, and right after a wake.
- That Windows calls `ReportResult` after a good sign-in too, and before `UnAdvise`. If it does not, `LastResult`
  stays empty, the feature pauses after three unlocks a day, and step 7 needs another way to see success.
- That LogonUI makes the provider on a thread with a window loop (a single-threaded apartment), as we ask for in the
  registry. If not, the DLL offers no tile. With our pretend sign-in screen it works.
- How the error text looks when the tile goes away right after it.
- The password window: how it looks, and that it takes a password and not only the PIN.
- `install` and `remove` for real. Only their order, their undo and the helpers below them are tested.
- Reading and storing the LSA secret.
- That normal sign-in, fast user switching and Remote Desktop feel the same as before.

## First test: checklist for the owner

Before:

- [ ] Know your Windows **password**, not only the PIN. Sign in with it once.
- [ ] Make a restore point, and have the "If sign-in ever misbehaves" part open **on the phone**.
- [ ] Try Safe Mode once before installing, so you know the way in.
- [ ] Close games and streams, save your work.
- [ ] Kynthos is in a protected folder. In `C:\Software` setup refuses with exit code 10.
- [ ] `kynthos-signin-setup status` shows `"installed":false`.

Install, and check that nothing got worse:

- [ ] Run `install`. Type a wrong password once: it must ask again. Then the right one. `status` shows
      `"installed":true`.
- [ ] Lock with Win+L. Do **not** use the phone. PIN and password look the same as before, there is no Kynthos tile.
      Sign in with the PIN.
- [ ] Lock again, sign in with the password.
- [ ] Cold boot: shut down fully, switch on. The normal lock screen stays until you sign in, no Kynthos tile.
- [ ] Restart: the same.

Unlock, one step harder each time:

- [ ] Lock, press a key so the sign-in page shows, then send one pass. It unlocks. `last_result` is `signed_in`.
- [ ] Right after it, `open_attempts` is `0`. **If it is `1`,** `ReportResult` did not come after a success, or came
      too late. Write that down and stop here: it has to be solved first.
- [ ] Lock, leave the picture up, send one pass. **Write down what happens.** If nothing: press a key within two
      minutes and see whether it unlocks then.
- [ ] Sleep, wake from the phone, send one pass. Again with the picture up.
- [ ] Lock, send a pass, unlock with the PIN meanwhile. Lock again: it must stay locked.
- [ ] The same, but press Enter on the PIN at the very moment the pass is sent. Do it five times. Windows signs in
      each time, without a black or flashing screen.
- [ ] Fast user switching (needs a second account): with your session locked, the other account signs in as usual and
      sees no Kynthos tile. A pass sent meanwhile does not open your session on their screen.
- [ ] Remote Desktop, if this PC takes it (Windows Home does not): connecting and the lock screen after it work as
      before.

Failure on purpose:

- [ ] Change the Windows password. Lock and send one pass: it fails once with a clear text, and the tile goes away.
      Send another one: it is refused and nothing is tried. Sign in with the new password.
- [ ] `status` shows `"needs_new_password":true`. Run `install` again: it works again.

End:

- [ ] Run `remove`. `status` shows `"installed":false,"partial":false`. Lock and sign in as usual. Restart once more.

## Sources

1. Microsoft Entra blog, "Testing a credential provider":
   <https://techcommunity.microsoft.com/blog/microsoft-entra-blog/testing-a-credential-provider/243178>
2. Microsoft Q&A 6053159 (a user's LogonUI trace):
   <https://learn.microsoft.com/en-us/answers/questions/6053159/unlock-fails-with-status-logon-failure-status-inte>
3. MSDN forum, "Credential Provider - detect Lock screen and submit button question". Only the search summary could be
   read, the archive page is gone:
   <https://social.msdn.microsoft.com/Forums/en-US/1e47dfe3-b4ab-4c2c-978c-60cb19c01a0c/credential-provider-detect-lock-screen-and-submit-button-question?forum=windowssecurity>
4. Dennis Babkin, "Sequence of calls to a credential provider in Windows":
   <https://dennisbabkin.com/blog/?t=sequence-of-calls-to-credential-provider-in-windows>
5. Microsoft, `ICredentialProvider::GetCredentialCount`:
   <https://learn.microsoft.com/en-us/windows/win32/api/credentialprovider/nf-credentialprovider-icredentialprovider-getcredentialcount>
6. Microsoft, `ICredentialProviderEvents::CredentialsChanged`:
   <https://learn.microsoft.com/en-us/windows/win32/api/credentialprovider/nf-credentialprovider-icredentialproviderevents-credentialschanged>
7. Microsoft Q&A 6079966 (answers by a moderator, not product documentation):
   <https://learn.microsoft.com/en-us/answers/questions/6079966/supported-windows-11-integration-for-remote-assist>
8. Microsoft, Custom Logon, "Disable Lock Screen":
   <https://learn.microsoft.com/en-us/windows/configuration/custom-logon/>
9. Microsoft's sample the packing follows:
   <https://github.com/microsoft/Windows-classic-samples/tree/main/Samples/CredentialProvider>
