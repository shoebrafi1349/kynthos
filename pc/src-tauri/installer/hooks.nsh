; Kynthos installer hooks (Tauri NSIS template, bundle.windows.nsis.installerHooks).
;
; This file is included before the template defines PRODUCTNAME, so the name
; is written out here.

; Kynthos installs for all users into C:\Program Files\Kynthos (nsis.installMode perMachine), so nobody
; can change it without administrator rights. Installer and uninstaller therefore run elevated, and
; SHCTX, $APPDATA and $DESKTOP mean "all users" unless a macro switches to the current user.
;
; The same folder holds what Kynthos's own elevated setups put there (fan-helper, signin, staging,
; service). The app's copies of those setup files ship in fan-helper-files and signin-files, so
; installing, updating and uninstalling never write over or delete the installed ones.

; Remove the one-time install approval (scheduled task Kynthos_InstallerService and the protected
; service copy in Program Files) when Kynthos is uninstalled. Both need administrator rights and
; the uninstaller runs as the user, so the service exe does it after one UAC prompt. Skipped when
; this is only the old version being replaced by an update: the copy then just becomes stale.
; If the installed service exe is gone, the protected copy does the clean-up itself (it re-runs
; from a temporary copy so it can delete its own folder).
!macro NSIS_HOOK_PREUNINSTALL
  ; First of all the Windows sign-in part, while its setup program is still here.
  ${If} $UpdateMode <> 1
    !insertmacro KynthosSignInRemove
  ${EndIf}
  ${If} $UpdateMode <> 1
  ${AndIf} ${FileExists} "$PROGRAMFILES64\Kynthos\service\FitLauncherService.exe"
    ${If} ${FileExists} "$INSTDIR\FitLauncherService.exe"
      ExecShellWait "runas" "$INSTDIR\FitLauncherService.exe" "--disable-elevation" SW_HIDE
    ${Else}
      ExecShellWait "runas" "$PROGRAMFILES64\Kynthos\service\FitLauncherService.exe" "--disable-elevation" SW_HIDE
    ${EndIf}
  ${EndIf}
  ; Remove the firewall rules made at install (not when only the old version is being replaced).
  ${If} $UpdateMode <> 1
    !insertmacro KynthosFirewallRemove
  ${EndIf}
  ; Remove the case fan helper (scheduled task and its Program Files copy), if case fans were ever set up.
  ${If} $UpdateMode <> 1
    !insertmacro KynthosFanHelperRemove
  ${EndIf}
!macroend

; Windows Firewall rules, made before Kynthos ever runs so Windows never shows its "Allow access"
; prompt (a Cancel there creates a Block rule that silently breaks the phone link). Same rules as
; the setup step in kynthos-setup (install_engine.rs firewall_lines): the remote API (TCP 47110),
; discovery (UDP 5353) and the beacon (UDP 47111), every profile, local subnet only, except the API
; rule, which also admits the Tailscale range (100.64.0.0/10), as in install_engine.rs.
; First every rule for Kynthos.exe is deleted, which also removes a Block rule Windows made. The rules
; are written again on every install, so they follow the program if its folder changes.
!macro KynthosFirewallWrite FILEVAR LINE
  FileWrite ${FILEVAR} '${LINE}$\r$\n'
!macroend

!macro KynthosNetsh ARGS
  nsExec::Exec '"$SYSDIR\netsh.exe" advfirewall firewall ${ARGS}'
  Pop $0
!macroend

!macro KynthosFirewallRemove
  !insertmacro KynthosNetsh 'delete rule name=all dir=in program="$INSTDIR\Kynthos.exe"'
  !insertmacro KynthosNetsh 'delete rule name="Kynthos"'
  !insertmacro KynthosNetsh 'delete rule name="Kynthos tailnet"'
  !insertmacro KynthosNetsh 'delete rule name="Kynthos discovery"'
  !insertmacro KynthosNetsh 'delete rule name="Kynthos beacon"'
!macroend

!macro KynthosFirewallAdd
  !insertmacro KynthosFirewallRemove
  !insertmacro KynthosNetsh 'add rule name="Kynthos" dir=in action=allow program="$INSTDIR\Kynthos.exe" profile=any remoteip=localsubnet,100.64.0.0/10 protocol=tcp localport=47110'
  !insertmacro KynthosNetsh 'add rule name="Kynthos discovery" dir=in action=allow program="$INSTDIR\Kynthos.exe" profile=any remoteip=localsubnet protocol=udp localport=5353'
  !insertmacro KynthosNetsh 'add rule name="Kynthos beacon" dir=in action=allow program="$INSTDIR\Kynthos.exe" profile=any remoteip=localsubnet protocol=udp localport=47111'
!macroend

; An older Kynthos installed for one user only (for example in C:\Software\Kynthos). Its program files,
; shortcuts and uninstall entry are removed here, after the new copy is in place and the app has been
; closed. Its own uninstaller is deliberately not run: nothing it does beyond this is wanted (the
; person's data, the sign-in part and the case fan helper all stay). Only files Kynthos shipped are
; deleted, by name, and folders only when empty.
!macro KynthosRemovePerUserCopy
  SetShellVarContext current
  ReadRegStr $1 HKCU "Software\fitlauncher\Kynthos" ""
  ${If} $1 != ""
  ${AndIf} $1 != $INSTDIR
  ${AndIf} ${FileExists} "$1\Kynthos.exe"
    !insertmacro KynthosNetsh 'delete rule name=all dir=in program="$1\Kynthos.exe"'
    Delete "$1\Kynthos.exe"
    Delete "$1\uninstall.exe"
    Delete "$1\FitLauncherService.exe"
    Delete "$1\fan-helper\*.dll"
    Delete "$1\fan-helper\KynthosFanHelper.exe"
    Delete "$1\fan-helper\README.txt"
    RMDir "$1\fan-helper"
    Delete "$1\signin\*.dll"
    Delete "$1\signin\kynthos-signin-setup.exe"
    Delete "$1\signin\README.txt"
    RMDir "$1\signin"
    RMDir "$1"
    Delete "$SMPROGRAMS\Kynthos.lnk"
    Delete "$SMPROGRAMS\Kynthos\Kynthos.lnk"
    RMDir "$SMPROGRAMS\Kynthos"
    ${If} ${FileExists} "$DESKTOP\Kynthos.lnk"
      Delete "$DESKTOP\Kynthos.lnk"
      SetShellVarContext all
      CreateShortcut "$DESKTOP\Kynthos.lnk" "$INSTDIR\Kynthos.exe"
      SetShellVarContext current
    ${EndIf}
    DeleteRegValue HKCU "Software\Microsoft\Windows\CurrentVersion\Run" "Kynthos"
    DeleteRegKey HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\Kynthos"
    DeleteRegKey HKCU "Software\fitlauncher\Kynthos"
    DeleteRegKey /ifempty HKCU "Software\fitlauncher"
    ; The sign-in task must not keep pointing at the removed copy until Kynthos is next opened.
    nsExec::Exec `"$SYSDIR\WindowsPowerShell\v1.0\powershell.exe" -NoProfile -NonInteractive -Command "if (Get-ScheduledTask -TaskName Kynthos -ErrorAction SilentlyContinue) { Set-ScheduledTask -TaskName Kynthos -Action (New-ScheduledTaskAction -Execute '$INSTDIR\Kynthos.exe' -Argument '--supervise') }"`
    Pop $0
  ${EndIf}
  SetShellVarContext all
!macroend

; Case fan helper removal. The helper is asked to hand the fans back to the BIOS and quit (it watches
; for fan-helper.stop beside its key), then the elevated uninstaller removes the scheduled task "Kynthos fan
; helper" and the copy in Program Files. Nothing happens on a PC where case fans were never turned on.
!macro KynthosFanHelperRemove
  ${If} ${FileExists} "$PROGRAMFILES64\Kynthos\fan-helper\KynthosFanHelper.exe"
    SetShellVarContext current
    FileOpen $3 "$APPDATA\app.kynthos.pc\remote\fan-helper.stop" w
    FileClose $3
    FileOpen $3 "$APPDATA\com.fitlauncher.personal\remote\fan-helper.stop" w
    FileClose $3
    SetShellVarContext all
    Sleep 6000
    ; The uninstaller is already elevated, so nothing is written to a folder other programs can change.
    nsExec::Exec '"$SYSDIR\schtasks.exe" /End /TN "Kynthos fan helper"'
    Pop $0
    nsExec::Exec '"$SYSDIR\schtasks.exe" /Delete /TN "Kynthos fan helper" /F'
    Pop $0
    RMDir /r "$PROGRAMFILES64\Kynthos\fan-helper"
  ${EndIf}
!macroend

; Wake and unlock removal: the tile on the Windows sign-in screen and the saved Windows password. Its own
; setup program takes both away after one permission prompt. Nothing happens on a PC where it was never
; turned on. If it is still there afterwards (the prompt was declined, or something is left until a restart),
; the uninstall stops, also a silent one: a saved password must not stay behind without its removal program.
!macro KynthosSignInRemove
  SetRegView 64
  ${Do}
    EnumRegValue $2 HKLM "SOFTWARE\KynthosSignIn" 0
    ${If} $2 == ""
      ${ExitDo}
    ${EndIf}
    ${IfNot} ${FileExists} "$INSTDIR\signin-files\kynthos-signin-setup.exe"
      MessageBox MB_OK|MB_ICONEXCLAMATION "Wake and unlock is still on this PC, but its removal program is missing. Install Kynthos again and turn Wake and unlock off under Setup and health." /SD IDOK
      ${ExitDo}
    ${EndIf}
    ExecShellWait "runas" "$INSTDIR\signin-files\kynthos-signin-setup.exe" "remove" SW_HIDE
    EnumRegValue $2 HKLM "SOFTWARE\KynthosSignIn" 0
    ${If} $2 != ""
      MessageBox MB_RETRYCANCEL|MB_ICONEXCLAMATION "Wake and unlock is still on this PC, with your saved Windows password. Choose Retry, then Yes, to remove it. If that does not help, choose Cancel, restart the PC and uninstall Kynthos again." /SD IDCANCEL IDRETRY +2
      Abort
    ${EndIf}
  ${Loop}
  SetRegView lastused
!macroend

!macro NSIS_HOOK_POSTINSTALL
  !insertmacro KynthosFirewallAdd
  !insertmacro KynthosRemovePerUserCopy
!macroend

; With "delete app data", the links left under the old data folder name go too. RMDir without /r
; removes a link or an empty folder, never a folder that still holds anything.
!macro NSIS_HOOK_POSTUNINSTALL
  ${If} $DeleteAppDataCheckboxState = 1
  ${AndIf} $UpdateMode <> 1
    SetShellVarContext current
    RMDir "$APPDATA\com.fitlauncher.personal"
    RMDir "$LOCALAPPDATA\com.fitlauncher.personal"
  ${EndIf}
!macroend
