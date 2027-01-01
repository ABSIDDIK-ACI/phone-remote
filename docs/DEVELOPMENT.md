# Development notes
- `pc/` Go program (tray icon, settings page, Wi-Fi and Bluetooth listeners, mouse/keyboard, red dot). `dev_other.go` is a stand-in for tests on Linux.
- `cp/` C++ credential provider DLL for the Windows sign-in screen. Zero tiles until an unlock arrives; one attempt per approval.
- `android/` phone app (Java shell, `assets/` holds the screens). `android/build.sh` signs with `android/release.keystore`, using the password in `KS_PASS` or `android/keystore.pass`, and makes a new key if there is none. Neither is in this repository. Always sign with the same key, and raise versionCode for each new build, or phones refuse the update.
- `installer/setup.nsi` NSIS installer. `build.sh` builds everything into `out/`.
- `tests/` e2e.sh (phone link code against the stand-in), ui.py (both interfaces), wine.sh (real installer and PC program), signin_sim.cpp (sign-in screen simulator), robo/ (Android launch).
Link: P-256 ECDH + pre-shared key, HMAC key confirmation, AES-256-GCM. TCP and UDP port 47815, Bluetooth RFCOMM 5e1f0a92-7c34-4b0e-9d61-2f8a43c715e0.
Unlock: the Windows password is stored on the PC sealed with a random key. Only the phone holds that key, in its key store behind the fingerprint.
Installer: runs as the user; administrator steps are a second silent run of itself (/ROLE=system). Switches for tests: /S /MODE=me|all /UNLOCK=0|1.
Quick unlock: after a fingerprint unlock the PC keeps, in memory only, the password sealed with a random pass that only the phone holds. The PC drops it once it has been locked for quickLimit (1 hour, server.go) or restarts; every unlock gives a new pass. The widget and the icon shortcut (UnlockWidget, UnlockActivity) connect when tapped, then unlock a locked PC or lock an open one.
Bluetooth: an unpaired (insecure) RFCOMM link is tried first, since the app does its own encryption; Android pairing is only the fallback. BLUETOOTH_CONNECT must be granted first.
Two Windows users: only the session with the screen holds the port.
Known limits: windows running as administrator only with the switch below (1.9), the dimmed Windows permission screen never; Intel/AMD 64-bit Windows only, files are not code-signed.

## Internet mode (1.3)
- `pc/relay.js` is the relay, a Cloudflare Worker with one Durable Object per PC. `pc/relay.go` uploads it with a token the user pastes in the settings page (used once, never stored) and keeps the PC's outgoing connection.
- `android/.../Ws.java` is the phone's WebSocket client. Automatic mode looks nearby for up to 5 seconds first, then uses the internet.
- The relay carries the same encrypted link as Wi-Fi and Bluetooth. Over it, the PC refuses pairing and tap-only unlock.
- Tests: `tests/far.sh`, `tests/robo.sh` (FarTest). The upload is only tested against a stand-in for Cloudflare.

## Sign-in after a restart (1.5)
- `PhoneRemoteService.exe` is the PC program again, run with `--service` as the Windows service PhoneRemoteSignIn (`service_windows.go`, `signin.go`). It answers phones only while nobody is signed in on the PC, and steps aside 3 seconds after somebody is.
- Each user's PC program registers its unlock phones with the service over a named pipe (owner checked on one side, user checked on the other). Stored under HKLM\SOFTWARE\PhoneRemote\SignIn, sealed for the service account.
- A finger is always needed there. The pass for tap-only unlock is handed to the PC program afterwards.
- `--wake` presses one key on the sign-in screen when it does not answer. Log: `service.log` in Program Files.
- Tests: `tests/boot.sh`, `TestShare` under Wine. A real Windows sign-in screen cannot be tested there.

## Files and folder sync (1.6)
- Copy only, by design. There is no message for delete, move, rename or overwrite. Files go only over Wi-Fi, a hotspot or Bluetooth, never through the relay; the PC refuses them there.
- `pc/files.go` describes the messages; `Files.java` is the phone side. A copy is written under a temporary name and gets a free name at the end.
- `Sync.java` runs on the phone and compares both folders with what it copied before (`sync-*.json` in the app's data). Changed files arrive as dated copies, deletions are not repeated. It runs when the app connects, every 15 minutes while open, and as `SyncJob` when closed.
- The PC gives out files only while unlocked, except from folders chosen for sync. It still receives files while locked.
- `pc/share.go`: "Send to phone" in the right-click menu (`--send`), registered by the installer under Software\Classes\*\shell\PhoneRemote. Windows 11 shows it under Show more options, because the short menu needs a signed app package.
- Android: Share menu entry on MainActivity, `TransferService` keeps a running copy alive. Browsing and sync need "all files access"; plain sharing does not.
- Tests: `tests/files.sh`, `tests/files_page.sh`, `tests/wine.sh` (WinFiles), `tests/robo.sh` (FilesTest).

## Several PCs (phone app 1.7)
- `Vault` keeps one preferences file per PC. The first PC stays in the file "pc" of earlier versions, which also holds the app's own settings (`g`), the list `pcs`, the chosen PC `cur` and the PC of each widget (`w:<id>`). Each PC has its own fingerprint key.
- `MainActivity.attach` swaps vault, link and files together. Widgets never fall back to another PC: a widget without a PC asks, one whose PC was removed says so.
- `Link` leaves out addresses where another PC answered and searches for the right one by its number.
- Test: `tests/several.sh`. The PC program is unchanged (1.6.0).

## Trying files again (1.8, PC and phone)
- Every copy has a random key `k` that stays the same over all tries. A new try takes the line of the failed one, on both sides.
- The side that started a copy still knows where the file is, so it does the retry. The other side sends `again` with the key.
- A retry starts the file from the beginning. The lists live in memory: they are gone when the app or the PC program is closed. On the phone they are kept while another PC is shown (`MainActivity.unsent`).
- Files chosen on the PC page have no path. The page keeps them while it is open (`held`), otherwise they have to be chosen again.
- Tests: `retries` in FileCopy.java (`tests/files.sh`), `tests/files_page.sh`, `tests/ui.py`, `tests/several.sh`.

## Administrator windows (1.9, PC)
Off by default; both on and off need an administrator's approval. The setting is a value per Windows user in HKLM\SOFTWARE\PhoneRemote\Input, written by `PhoneRemoteService.exe --admin-windows on|off SID`. The sign-in service then starts `PhoneRemoteService.exe --input` in that user's session with the user's normal token plus UIAccess (not an administrator token). It takes only mouse and keyboard records over a named pipe, from the same session and only from a byte-identical program. Everything else in Phone Remote keeps its normal rights. Wine cannot mark a token for UIAccess, so the effect on real administrator windows needs a test on real Windows.

## Games (1.9, PC and phone)
Phone: `assets/game.js` (screens), `Pad.java` (joins fingers, tilt and gyro, sends the whole state up to 60 times a second and at least every 500 ms), `Pointer.java` (gyro aim, also sideways). PC: `pad.go` (keys, tapped steering keys, lets go of everything after 1.5 s of silence), `pad_windows.go` (Xbox 360 controller through the ViGEmBus driver, if the user installed it; it is not included). The message is described at the top of `pad.go`. Tests: `go test ./pc`, `tests/e2e.sh`, `ONLY=games tests/ui.py`.

## Look and themes (1.10, PC and phone)
Colours are variables at the top of `android/assets/index.html` and `pc/ui.html`; `data-theme` on the page picks dark or light. Blur is used only where something passes behind (bottom bar, sheets, questions), and nothing moves while the screen rests, so touches stay quick and the battery is spared. The phone keeps the choice as `dark` in its settings and also colours the system bars; the PC program keeps `theme` in its config, and follows Windows until the switch is used. The page draws behind the system bars; `edge` tells it how much room they take.
`Link.close` never closes on the main thread: the internet connection sends a goodbye, and Android ends an app that does so there.
Button layout (1.10): the end of `android/assets/game.js`. Only changes are stored, per arrangement (`shoot`, `drive`, `hand`), as parts of the screen, in the phone's `layout` setting.

## My commands (1.11, PC and phone)

`android/assets/cmds.js` keeps the user's own commands as JSON in the phone's shared settings (`cmds`), so they work with every paired PC. A command has a name, phrases, a button switch and up to 20 steps: open an app, a website, a file or folder, press keys, type text, wait, or lock and power (last step only, still asks first). Own phrases are checked before the built-in ones in `voice.js`, so the same phrase replaces a built-in command. Starting another command stops the one that is running.

The PC message `go` opens a website or a full path on a drive letter. `target` in `server.go` refuses everything else: network paths, other address types and anything with arguments. It is refused while the PC is locked. The PC says `go: true` in its state, and the phone asks for an update when it is missing.

## Updates (1.12, PC and phone)

Both programs read `update.json` from the latest public release on GitHub (`updateBase` in `pc/update.go`, `base` in `Update.java`). It holds the version, what is new, and the size and SHA-256 of both files, and is signed with ECDSA P-256. The private key `release/update.key` is never published. A release that is unsigned, changed or not newer is ignored, and a file that does not match is deleted. The PC looks a minute after it starts and every 6 hours, the phone when it opens and twice a day. Nothing is installed until the user chooses Update.

- PC: downloads the setup file, keeps it locked against changes, runs it with `/S /RELAUNCH`, which keeps the way it is installed. Windows asks for permission.
- Phone: hands the file to Android's PackageInstaller, which asks the user and accepts only the same signing key.

For each release: raise the versions, build, run `release/make.sh 1.13.0 "What is new."`, and publish **three** files: `PhoneRemoteSetup.exe`, `PhoneRemote.apk` and `update.json`. The tag has to be `v` and the version. A fork needs its own key and address.

`tests/update.sh` updates a real installation under Wine from a local stand-in for GitHub.

## The PC at hand (1.13, PC and phone)

`pc/desk.go`, `pc/desk_windows.go` and `android/assets/desk.js`. Everything here needs an unlocked PC and answers nothing at the lock screen.

- Clipboard: two buttons on the Keys page, text only, up to about 60 KB. Nothing is copied by itself.
- Media page: volume, battery, what is playing, open windows to bring to the front or close. The phone asks every 3 seconds while that page is open (9 over the internet). What is playing comes from Windows' media sessions, read by a helper process (`--playing`) that ends 20 seconds after the last question.
- Wake PC: the PC tells its network addresses, and the phone sends wake-up packets on the same network. Whether it works depends on the network adapter; the PC page shows if Windows allows it.
- Lock when I walk away: off by default, per phone, on the PC page. Every 20 seconds the PC asks the phone's Bluetooth for an answer. It locks after three misses in a row, only if the phone answered before, and never while another such phone is near or Bluetooth is off. It needs one connection over Bluetooth first, to learn the phone's address.

## The PC screen (1.14, PC and phone)
`pc/view.go` cuts the picture into 256 x 128 tiles and sends the ones that changed as JPEG; `ScreenView.java` draws them and turns touches into `at` messages (0 to 65535 across the screen). One picture is on its way at a time, the phone answers each with `viewed`. Wi-Fi gets up to 1920 wide, Bluetooth 1280. Calm parts are sent again sharper. It is refused over the internet and while the PC is locked, and the tray says when a phone starts looking.

## PC notifications (1.15, PC and phone)
`pc/notes_windows.go` reads Windows' own notification database, read only, through winsqlite3.dll. Microsoft does not document its layout, so an update of Windows may break it; the phone then says so. The phone keeps a resting connection in `NotesService.java`, which does not count as in use and answers about every four minutes. While the PC is locked only phones with fingerprint unlock get them. Not over the internet.

## Bangla (1.15, phone)
The page is written in English. `assets/lang.js` exchanges every text as it appears, with the words in `assets/bn.js`; `Say.java` reads the same file for what Android shows. A new text needs a line in `bn.js`; texts with a name or number in them go under `forms`. Names, files and window titles are left alone (the list `OWN` in `lang.js`). The test part `bangla` in `tests/ui.py` fails when English is left on a screen or a button gets too narrow.

## PC files without copying (1.16, PC and phone)
`read` asks for up to 1 MB of a file from any place in it (`look` in `pc/files.go`); the answer is `part` with size and time, the bytes, `end`. The same rules as for copying apply: unlocked PC, near only, and nothing is written. `PcFile.java` turns that into a file that can be read anywhere: pieces of 256 KB (32 KB over Bluetooth), a few ahead, up to 24 MB kept in memory. It waits up to 20 seconds when the link drops and notices when the file changes. `Viewer.java` shows photos (ImageDecoder), videos and music (MediaPlayer on a MediaDataSource), PDF (PdfRenderer on a proxy file descriptor) and text. Which endings open is listed in `KIND` in `files.js`. The PC says `peek` in `st` when it can do this.

## Several PCs as one desk (1.17, PC and phone)
- `pc/link.go`: this PC joins another one the way a phone does (`clientHandshake`, pairing with `k:"pc"`). The entry in the list of devices has `link` on the PC that controls, and `pc` on the one that is controlled. The key of a `link` entry is refused for coming in, so a controlled PC can never control back; for both directions each PC adds the other. Local network only (`nearby`).
- A PC that shows a code is found by `PRMQ2` and a tag made from the code; later it is found by its PC number as before.
- `pc/cross.go`: `crossing` is the controlling side (which edge, what is held, the queue), `guest` the controlled side. Messages: `in`, `mv`, `kd`, `leave`, and `out` back; see the top of `link.go`. Held keys are let go whenever the pointer goes home or the link ends. Corners do not cross, nor does a drag.
- `pc/cross_windows.go`: low-level mouse and keyboard hooks, on only while another PC is connected. They ignore what programs send, so two PCs cannot feed each other. Windows hides input meant for administrator windows from them.
- A phone's mouse and keys follow the pointer to the other PC (`crossing.phone`); `hop` chooses a PC by name, `st.pcs` and `st.at` fill the row at the top of the Mouse and Keys pages.
- Copied text goes along (`clip`, `clipget` with `k:"desk"`), except what a password manager marks as private.
- The other PC's screen is the phone's screen view, passed to the settings page by `/api/pc-screen`; files use the same code as with a phone.
- Tests: `link_test.go`, `cross_windows_test.go`, `tests/desk_page.py` (two stand-ins and the page), `tests/wine_desk.sh` (the Windows program in both roles).

## The phone on the lock screen (1.18, PC and phone)
- Off by default; on and off need an administrator (`--lock-screen on|off SID`, value per Windows user in HKLM\SOFTWARE\PhoneRemote\LockInput). `pc/lockscreen_windows.go`.
- While that user's session is locked, the service runs `PhoneRemoteService.exe --lock-input SID` on the Winlogon desktop. It takes only mouse and keyboard records, only from a byte-identical program in the same session, over a pipe that the PC program accepts only when Windows owns it.
- The dimmed permission question (UAC) appears on the same desktop. So the helper checks before every step that the session is locked, and ends within 0.1 s after it is not.
- Only phones nearby may use it: not over the internet, and not a linked PC (`server.mayTouch`). The sign-in screen after a restart is not covered.
- Tests: `TestLockInput` (Wine), `TestLockScreenTouch`. The real lock screen needs a test on real Windows.
