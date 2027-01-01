# Phone Remote

Control a Windows PC from an Android phone: mouse, keyboard, media keys, presentations, voice, files, and unlocking with the phone's fingerprint.

It works over the same Wi-Fi or hotspot, over Bluetooth alone, and, if you set it up, over the internet through a relay in your own Cloudflare account. No sign-up is needed for the first two.

| Touchpad | Presentation | Files |
|---|---|---|
| ![Touchpad](docs/images/pad.png) | ![Presentation remote](docs/images/present.png) | ![Files](docs/images/files.png) |

| Game pad | Steering wheel |
|---|---|
| ![Game pad](docs/images/gamepad.png) | ![Steering wheel](docs/images/steering.png) |

## What it does

- **Touchpad, keyboard and media keys.** The phone's motion sensor can also move the pointer.
- **The PC's screen on the phone.** Tap, drag, scroll and zoom on it. Only near the PC, over Wi-Fi, a hotspot or Bluetooth.
- **Open PC files on the phone** without copying them: photos, videos, music, PDF and text. Near the PC only.
- **Shared clipboard.** Send copied text to the PC, or copy text from it.
- **Volume, battery, what is playing and open windows** of the PC, on the Media page.
- **Presentation remote** with a red dot on the screen.
- **Game pad and steering wheel.** Aim by turning the phone, or tilt it to steer. Games see a keyboard and mouse. If you install the free [ViGEmBus](https://github.com/nefarius/ViGEmBus/releases) driver, they see an Xbox 360 controller. The driver is a separate project that is no longer developed. Some online games do not allow this kind of input. Buttons can be moved, resized and hidden.
- **Dark and light themes** on the phone and the PC.
- **Fingerprint unlock.** The first unlock needs a finger. After that a tap is enough until the PC has been locked for an hour. The app asks for the finger again when the unlock goes over the internet or follows a restart.
- **Home-screen widget** that locks and unlocks the PC.
- **Wake the PC, and lock it when you walk away.** Waking depends on the PC's network adapter. Walk-away lock uses Bluetooth and is off by default.
- **PC notifications on the phone**, also with the app closed, near the PC only. Off by default.
- **English and Bangla** app menus.
- **Voice commands and dictation** in English and Bangla.
- **My commands**: your own voice phrases and one-tap buttons that open apps, websites and files, press shortcuts and type text, several steps in a row.
- **Updates**: both programs tell you about a new version and install it when you choose Update. They look at this project's releases on GitHub, and only accept files signed for it.
- **File sharing and folder sync**, over Wi-Fi, a hotspot or Bluetooth only. Files are copied, never moved, deleted or overwritten. Failed files can be retried one by one or all together.
- **Several PCs and several phones.** One phone can control more than one PC, and one PC can have more than one phone.
- Use several PCs as one desk: push the pointer over the screen edge to the next PC and type there, with copied text going along. See another PC's screen in a window, and copy files between PCs. A phone connected to one PC reaches the others.

## Install

You need 64-bit Windows 10 or 11 on an Intel or AMD PC, and Android 9 or later.

1. Run `PhoneRemoteSetup.exe` on the PC. Choose whether to install it only for you or for everyone on the PC.
2. Install `PhoneRemote.apk` on the phone. Android asks you to allow installing from this source.
3. On the PC, open Phone Remote and press **Show code**. Enter or scan the code in the phone app.

The files are not signed by a known publisher, so Windows and Android show a warning. Fingerprint unlock and sign-in after a restart need an administrator during setup.

## Security

- Every connection is encrypted (P-256 key exchange with a pre-shared key, AES-256-GCM). A phone has to be paired with a one-time code first.
- For fingerprint unlock, the Windows password is kept on the PC, sealed with a key that only the phone holds, behind its fingerprint reader.
- The internet relay passes on encrypted messages and cannot read them. Pairing, files and tap-only unlock are refused over the internet.
- With control of administrator windows turned on, a harmful program already running in the same Windows account could try to use it. Leave it off unless you need it.
- A PC added to another one can be controlled by it, and both can copy files from each other. Add only PCs you trust. The controlled PC cannot control back.
- With control of the lock screen turned on, every paired phone nearby can type there. The Windows password or PIN is still needed.
- Anyone holding a paired phone that is unlocked may be able to control the PC. Pair only devices you trust, and remove lost ones from the **Phones** list.

This is a personal project. It has not had an independent security review. On a work PC, ask your IT department before you install it, because it adds a sign-in option to Windows.

## Known limits

- It has been tested mostly with automated tests and simulated devices.
- Windows that run as administrator can be controlled only after an administrator turns this on in the PC program. It is off by default. The dimmed Windows permission screen always needs the PC's own mouse and keyboard.
- Administrator windows and the Xbox controller have not been tested on a real PC yet.
- The screen view, wake, walk-away lock and notifications have not been tested on real devices yet.
- Word, Excel and other files have to be copied to the phone to open them. Some video formats may not play. Opening PC files has not been tested on a real phone yet.
- Several PCs as one desk works on the same network only, and has not been tested on real PCs yet. The mouse cannot be taken away while an administrator window of the first PC is in front. Each extra PC stands directly beside the PC with the mouse, one at each side.
- The phone's mouse and keyboard work on the lock screen only after an administrator turns this on in the PC program, only nearby, and not on the first sign-in screen after a restart. This has not been tested on a real PC yet.
- The menus of the PC program are in English only.
- Windows does not document where it keeps notifications, so a Windows update may stop them from arriving.
- A retried file starts again from the beginning.
- On Windows 11, **Send to phone** is under **Show more options** in the right-click menu.

## Build

`build.sh` builds the PC program, the unlock component, the installer and the phone app into `out/`. It runs on Linux and needs Go, mingw-w64, NSIS, a JDK and the Android 35 SDK. Set `KS_PASS` to the password of your own signing key; a new key is made if you have none. A phone app you build yourself cannot update one signed with another key.

See [docs/DEVELOPMENT.md](docs/DEVELOPMENT.md) for how it works and how to run the tests, and [licenses](licenses/README.md) for the third-party parts.
