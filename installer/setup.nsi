; Runs as the signed-in user. Steps that need administrator rights are done by a second,
; silent run of this same file (/ROLE=system), so "Only for me" really belongs to this user.
Unicode true
!include MUI2.nsh
!include nsDialogs.nsh
!include x64.nsh
!include WinVer.nsh
!include FileFunc.nsh
!define VER "1.18.0"
!ifndef HELPER
  !define HELPER "$EXEPATH" ; tests use a missing file to act out a declined prompt
!endif
!ifndef OUT
  !define OUT "..\out\PhoneRemoteSetup.exe"
!endif
!define CLSID "{8C5C7D0E-3B1F-4E57-9A52-6D2F0B7E41C9}"
!define UNINST "Software\Microsoft\Windows\CurrentVersion\Uninstall\PhoneRemote"
!define RUNKEY "Software\Microsoft\Windows\CurrentVersion\Run"
!define VERB "Software\Classes\*\shell\PhoneRemote"
!define MARK "Software\PhoneRemote"
!define PROV "SOFTWARE\Microsoft\Windows\CurrentVersion\Authentication\Credential Providers\${CLSID}"
!define NETS "LocalSubnet,10.0.0.0/8,172.16.0.0/12,192.168.0.0/16"
!define SVC "PhoneRemoteSignIn"
!define PF "$PROGRAMFILES64\Phone Remote"
!define MINE "$LOCALAPPDATA\Programs\Phone Remote"
Name "Phone Remote"
OutFile "${OUT}"
RequestExecutionLevel user
SetCompressor /SOLID lzma
Var Mode      ; me | all
Var Role      ; system in the elevated run
Var Again     ; 1 when the app updates itself and has to open again
Var Unlock    ; 1 | 0
Var App       ; full path of PhoneRemote.exe
Var RadioMe
Var RadioAll
!define MUI_ICON "..\pc\app.ico"
!define MUI_COMPONENTSPAGE_SMALLDESC
!define MUI_FINISHPAGE_RUN
!define MUI_FINISHPAGE_RUN_TEXT "Open Phone Remote and add a phone"
!define MUI_FINISHPAGE_RUN_FUNCTION OpenApp
Page custom ChoicePage ChoiceLeave
!insertmacro MUI_PAGE_COMPONENTS
!insertmacro MUI_PAGE_INSTFILES
!insertmacro MUI_PAGE_FINISH
!insertmacro MUI_UNPAGE_CONFIRM
!insertmacro MUI_UNPAGE_INSTFILES
!insertmacro MUI_LANGUAGE English
VIProductVersion 1.18.0.0
VIAddVersionKey ProductName "Phone Remote"
VIAddVersionKey FileDescription "Phone Remote setup"
VIAddVersionKey FileVersion "${VER}"
VIAddVersionKey LegalCopyright ""

Function OpenApp
  Exec '"$WINDIR\explorer.exe" "$App"'
FunctionEnd

Function .onInstSuccess
  ${If} $Again == 1
    Call OpenApp
  ${EndIf}
FunctionEnd
Function .onInstFailed
  ${If} $Again == 1 ; still the old version
    Call OpenApp
  ${EndIf}
FunctionEnd

Function ChoicePage
  !insertmacro MUI_HEADER_TEXT "Who will use Phone Remote?" "Choose who to install it for on this PC."
  nsDialogs::Create 1018
  Pop $0
  ${NSD_CreateRadioButton} 0 8u 100% 12u "Only for me"
  Pop $RadioMe
  ${NSD_CreateLabel} 14u 22u 95% 26u "Installs in your own Windows account and starts when you sign in. Other people on this PC do not get it. You can say no to the administrator prompt, but then fingerprint unlock is left out."
  Pop $0
  ${NSD_CreateRadioButton} 0 60u 100% 12u "For everyone on this PC"
  Pop $RadioAll
  ${NSD_CreateLabel} 14u 74u 95% 26u "Installs for every Windows account. It starts for whoever signs in, and each person adds their own phone. Needs an administrator."
  Pop $0
  ${If} $Mode == all
    ${NSD_Check} $RadioAll
  ${Else}
    ${NSD_Check} $RadioMe
  ${EndIf}
  nsDialogs::Show
FunctionEnd
Function ChoiceLeave
  ${NSD_GetState} $RadioAll $0
  ${If} $0 == ${BST_CHECKED}
    StrCpy $Mode all
  ${Else}
    StrCpy $Mode me
  ${EndIf}
FunctionEnd

!macro RemoveAppForAll
  SetShellVarContext all
  DeleteRegValue HKLM "${RUNKEY}" "PhoneRemote"
  DeleteRegKey HKLM "${UNINST}"
  DeleteRegKey HKLM "${VERB}"
  Delete "$SMPROGRAMS\Phone Remote.lnk"
  Delete "${PF}\PhoneRemote.exe"
  Delete "${PF}\Uninstall.exe"
!macroend
!macro RemoveAppForMe
  SetShellVarContext current
  DeleteRegValue HKCU "${RUNKEY}" "PhoneRemote"
  DeleteRegKey HKCU "${UNINST}"
  DeleteRegKey HKCU "${VERB}"
  Delete "$SMPROGRAMS\Phone Remote.lnk"
  Delete "${MINE}\PhoneRemote.exe"
  Delete "${MINE}\Uninstall.exe"
  RMDir "${MINE}"
!macroend
; The service that answers the phone while nobody is signed in.
!macro StopService
  nsExec::Exec '"$SYSDIR\sc.exe" stop ${SVC}'
  Pop $0
  ${For} $R3 1 40 ; the file can be replaced once the service has ended
    ${IfNot} ${FileExists} "${PF}\PhoneRemoteService.exe"
      ${ExitFor}
    ${EndIf}
    ClearErrors
    FileOpen $R4 "${PF}\PhoneRemoteService.exe" a
    ${IfNot} ${Errors}
      FileClose $R4
      ${ExitFor}
    ${EndIf}
    Sleep 250
  ${Next}
  nsExec::Exec '"$SYSDIR\sc.exe" delete ${SVC}'
  Pop $0
!macroend
!macro RemoveUnlock
  !insertmacro StopService
  DeleteRegKey HKLM "${MARK}\SignIn"
  DeleteRegKey HKLM "${MARK}\Input"
  DeleteRegKey HKLM "${MARK}\LockInput"
  Delete /REBOOTOK "${PF}\PhoneRemoteService.exe"
  Delete "${PF}\service.log"
  Delete "${PF}\service.log.old"
  DeleteRegKey HKLM "${PROV}"
  DeleteRegKey HKLM "SOFTWARE\Classes\CLSID\${CLSID}"
  Delete /REBOOTOK "${PF}\PhoneRemoteUnlock.dll"
!macroend
!macro StopApp
  nsExec::Exec '"$SYSDIR\taskkill.exe" /f /im PhoneRemote.exe'
  Pop $0
  Sleep 500
!macroend
!macro ListApp ROOT
  ; "Send to phone" when files are right-clicked
  WriteRegStr ${ROOT} "${VERB}" "" "Send to phone"
  WriteRegStr ${ROOT} "${VERB}" "Icon" '"$App"'
  WriteRegStr ${ROOT} "${VERB}" "MultiSelectModel" "Player"
  WriteRegStr ${ROOT} "${VERB}\command" "" '"$App" --send "%1"'
  WriteRegStr ${ROOT} "${RUNKEY}" "PhoneRemote" '"$App" --background'
  WriteRegStr ${ROOT} "${UNINST}" "DisplayName" "Phone Remote"
  WriteRegStr ${ROOT} "${UNINST}" "DisplayVersion" "${VER}"
  WriteRegStr ${ROOT} "${UNINST}" "DisplayIcon" "$App"
  WriteRegStr ${ROOT} "${UNINST}" "UninstallString" '"$OUTDIR\Uninstall.exe"'
  WriteRegDWORD ${ROOT} "${UNINST}" "NoModify" 1
  WriteRegDWORD ${ROOT} "${UNINST}" "NoRepair" 1
!macroend

Function .onInit
  ${IfNot} ${RunningX64}
  ${OrIf} ${IsNativeARM64}
    MessageBox MB_ICONSTOP "Phone Remote needs 64-bit Windows on an Intel or AMD processor." /SD IDOK
    Abort
  ${EndIf}
  ${IfNot} ${AtLeastWin10}
    MessageBox MB_ICONSTOP "Phone Remote needs Windows 10 or 11." /SD IDOK
    Abort
  ${EndIf}
  SetRegView 64
  SetShellVarContext current
  StrCpy $Unlock 1
  ; Start from how it is installed now.
  StrCpy $Mode me
  ReadRegStr $0 HKLM "${UNINST}" "DisplayName"
  ${If} $0 != ""
    StrCpy $Mode all
  ${EndIf}
  ${GetParameters} $R0
  ClearErrors
  ${GetOptions} $R0 "/MODE=" $0
  ${IfNot} ${Errors}
    StrCpy $Mode $0
  ${EndIf}
  ClearErrors
  ${GetOptions} $R0 "/UNLOCK=" $0
  ${IfNot} ${Errors}
    StrCpy $Unlock $0
  ${EndIf}
  ClearErrors
  ${GetOptions} $R0 "/RELAUNCH" $0
  ${IfNot} ${Errors}
    StrCpy $Again 1
  ${EndIf}
  ${GetOptions} $R0 "/APP=" $App
  ${GetOptions} $R0 "/ROLE=" $Role
  ${If} $Role == system
    SetSilent silent
  ${EndIf}
FunctionEnd

; ---- elevated part ----
Function SystemPart
  !insertmacro StopApp
  SetOutPath "${PF}"
  ${If} $Mode == all
    SetShellVarContext all
    StrCpy $App "${PF}\PhoneRemote.exe"
    File "..\out\PhoneRemote.exe"
    WriteUninstaller "${PF}\Uninstall.exe"
    CreateShortCut "$SMPROGRAMS\Phone Remote.lnk" "$App"
    !insertmacro ListApp HKLM
  ${Else}
    !insertmacro RemoveAppForAll
  ${EndIf}
  nsExec::Exec '"$SYSDIR\netsh.exe" advfirewall firewall delete rule name="Phone Remote"'
  Pop $0
  nsExec::Exec '"$SYSDIR\netsh.exe" advfirewall firewall add rule name="Phone Remote" dir=in action=allow protocol=TCP localport=47815 program="$App" remoteip=${NETS} profile=any'
  Pop $0
  nsExec::Exec '"$SYSDIR\netsh.exe" advfirewall firewall add rule name="Phone Remote" dir=in action=allow protocol=UDP localport=47815 program="$App" remoteip=${NETS} profile=any'
  Pop $0
  ; The sign-in screen part always lives in Program Files, where only administrators can change it.
  ${If} $Unlock == 1
    !insertmacro StopService
    File /oname=PhoneRemoteService.exe "..\out\PhoneRemote.exe"
    File "..\out\PhoneRemoteUnlock.dll"
    WriteRegStr HKLM "SOFTWARE\Classes\CLSID\${CLSID}" "" "Phone Remote"
    WriteRegStr HKLM "SOFTWARE\Classes\CLSID\${CLSID}\InprocServer32" "" "${PF}\PhoneRemoteUnlock.dll"
    WriteRegStr HKLM "SOFTWARE\Classes\CLSID\${CLSID}\InprocServer32" "ThreadingModel" "Apartment"
    WriteRegStr HKLM "${PROV}" "" "Phone Remote"
    nsExec::Exec '"$SYSDIR\netsh.exe" advfirewall firewall add rule name="Phone Remote" dir=in action=allow protocol=TCP localport=47815 program="${PF}\PhoneRemoteService.exe" remoteip=${NETS} profile=any'
    Pop $0
    nsExec::Exec '"$SYSDIR\netsh.exe" advfirewall firewall add rule name="Phone Remote" dir=in action=allow protocol=UDP localport=47815 program="${PF}\PhoneRemoteService.exe" remoteip=${NETS} profile=any'
    Pop $0
    nsExec::Exec '"$SYSDIR\sc.exe" create ${SVC} binPath= "\"${PF}\PhoneRemoteService.exe\" --service" start= auto DisplayName= "Phone Remote sign-in"'
    Pop $0
    nsExec::Exec '"$SYSDIR\sc.exe" description ${SVC} "Lets a paired phone sign in to Windows after the PC starts."'
    Pop $0
    nsExec::Exec '"$SYSDIR\sc.exe" failure ${SVC} reset= 86400 actions= restart/5000/restart/30000/restart/60000'
    Pop $0
    nsExec::Exec '"$SYSDIR\sc.exe" start ${SVC}'
    Pop $0
  ${Else}
    !insertmacro RemoveUnlock
  ${EndIf}
  SetOutPath "$TEMP"
  RMDir "${PF}"
  WriteRegStr HKLM "${MARK}" "Mode" "$Mode"
  WriteRegStr HKLM "${MARK}" "Version" "${VER}"
FunctionEnd

Section "Phone Remote" SecMain
  SectionIn RO
SectionEnd
Section "Fingerprint unlock" SecUnlock
SectionEnd

Section "-Work"
  ${If} $Role == system
    Call SystemPart
    Goto done
  ${EndIf}
  ${IfNot} ${Silent}
    SectionGetFlags ${SecUnlock} $0
    IntOp $Unlock $0 & ${SF_SELECTED}
  ${EndIf}
  !insertmacro StopApp
  ReadRegStr $R2 HKLM "${UNINST}" "DisplayName"
  ${If} $Mode == all
    StrCpy $App "${PF}\PhoneRemote.exe"
  ${Else}
    StrCpy $App "${MINE}\PhoneRemote.exe"
  ${EndIf}
  DetailPrint "Asking for administrator rights"
  ClearErrors
  ExecShellWait "runas" "${HELPER}" '/S /ROLE=system /MODE=$Mode /UNLOCK=$Unlock /APP="$App"' SW_HIDE
  StrCpy $R1 1
  ${If} ${Errors}
    StrCpy $R1 0
  ${EndIf}
  ReadRegStr $0 HKLM "${MARK}" "Mode"
  ReadRegStr $1 HKLM "${MARK}" "Version"
  ${If} $0 != $Mode
  ${OrIf} $1 != ${VER}
    StrCpy $R1 0
  ${EndIf}
  ${If} $R1 == 0
    ${If} $Mode == all
      MessageBox MB_ICONSTOP "Installing for everyone needs an administrator. Nothing was changed. Run setup again, or choose Only for me." /SD IDOK
      SetErrorLevel 2
      Abort "Not installed."
    ${EndIf}
    ${If} $R2 != ""
      MessageBox MB_ICONSTOP "Phone Remote is installed for everyone now. Changing that to only you needs an administrator. Nothing was changed." /SD IDOK
      SetErrorLevel 2
      Abort "Not installed."
    ${EndIf}
  ${EndIf}
  ${If} $Mode == all
    !insertmacro RemoveAppForMe
  ${Else}
    SetShellVarContext current
    SetOutPath "${MINE}"
    File "..\out\PhoneRemote.exe"
    WriteUninstaller "${MINE}\Uninstall.exe"
    CreateShortCut "$SMPROGRAMS\Phone Remote.lnk" "$App"
    !insertmacro ListApp HKCU
    ${If} $R1 == 0
      MessageBox MB_ICONINFORMATION "Phone Remote is installed for you, without fingerprint unlock. If Windows asks about network access when it opens, choose Allow, or the phone can connect only over Bluetooth." /SD IDOK
    ${EndIf}
  ${EndIf}
  done:
SectionEnd

!insertmacro MUI_FUNCTION_DESCRIPTION_BEGIN
  !insertmacro MUI_DESCRIPTION_TEXT ${SecMain} "The app that takes commands from your phone. It starts with Windows."
  !insertmacro MUI_DESCRIPTION_TEXT ${SecUnlock} "Adds phone unlock to the Windows sign-in screen, also right after the PC starts. It does nothing for accounts that have not set up a phone. PINs and passwords keep working as before."
!insertmacro MUI_FUNCTION_DESCRIPTION_END

; ---- removal ----
Function un.onInit
  SetRegView 64
  ${GetParameters} $R0
  ${GetOptions} $R0 "/ROLE=" $Role
  ${If} $Role == system
    SetSilent silent
  ${EndIf}
FunctionEnd

Section Uninstall
  !insertmacro StopApp
  ${If} $Role == system
    !insertmacro RemoveAppForAll
    !insertmacro RemoveUnlock
    nsExec::Exec '"$SYSDIR\netsh.exe" advfirewall firewall delete rule name="Phone Remote"'
    Pop $0
    RMDir /REBOOTOK "${PF}"
    DeleteRegKey HKLM "${MARK}"
    Goto done
  ${EndIf}
  ReadRegStr $0 HKLM "${MARK}" "Mode"
  ${If} $0 != ""
    ClearErrors
    ExecShellWait "runas" "$INSTDIR\Uninstall.exe" "/S /ROLE=system" SW_HIDE
    ; The elevated copy finishes on its own; wait for its last step.
    ${For} $R1 1 60
      ReadRegStr $1 HKLM "${MARK}" "Mode"
      ${If} $1 == ""
      ${OrIf} ${Errors}
        ${ExitFor}
      ${EndIf}
      Sleep 250
    ${Next}
    ReadRegStr $1 HKLM "${MARK}" "Mode"
    ${If} $1 != ""
      MessageBox MB_ICONSTOP "Removing Phone Remote needs an administrator. Nothing was removed." /SD IDOK
      SetErrorLevel 2
      Abort "Not removed."
    ${EndIf}
  ${EndIf}
  !insertmacro RemoveAppForMe
  Delete "$LOCALAPPDATA\PhoneRemote\config.json"
  Delete "$LOCALAPPDATA\PhoneRemote\log.txt"
  Delete "$LOCALAPPDATA\PhoneRemote\log.txt.old"
  Delete "$LOCALAPPDATA\PhoneRemote\update\PhoneRemoteSetup.exe"
  RMDir "$LOCALAPPDATA\PhoneRemote\update"
  RMDir "$LOCALAPPDATA\PhoneRemote"
  done:
SectionEnd
