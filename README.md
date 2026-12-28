# Telegram Mod Iris

An Android Telegram client project built with Kotlin and Jetpack Compose.

## Current status

The app integrates the official TDLib Java client for phone/code/password authorization, chat synchronization, chat history with older-message pagination, text sending, scheduled messages (including a per-chat scheduled-message list), and media sending. The chat list supports title/recent-preview search, folders, unread badges, and ordering by recent activity. Multiple Telegram accounts can be added and switched; each account uses a separate TDLib database directory and a separate encrypted database key. In-chat translation uses Telegram/TDLib translation support. Incoming photos, videos, documents, audio, voice notes, animations, and stickers can be downloaded; downloaded photos are previewed and other files can be opened with Android apps. TDLib-managed media-cache optimization is available in settings. Optional Android notifications are shown for incoming messages while the Iris process is still running in the background; this is not reliable push delivery after Android stops the process. Notification content is marked private for lock-screen display. An optional biometric/device-credential app lock, read-receipt preference, automatic scroll-to-latest behavior, and local appearance controls are included. Native TDLib and APK CI builds have succeeded, but the current app still requires real-device testing; push notifications, calls, complete Telegram-style avatars and media presentation, and full real-device validation are not yet finished.

## Security and privacy

- Telegram API credentials and the local TDLib database key are encrypted with AES-256-GCM; their wrapping key is held by Android Keystore and is not exported by the app. On Android 9+, key use is restricted to an unlocked device. Each encrypted value authenticates its preference name as GCM additional authenticated data, preventing ciphertext from being swapped between stored fields.
- API Hash values are not embedded in generated BuildConfig fields and are cleared from Iris UI/singleton state after TDLib initialization.
- Android backup is disabled so the app's private Telegram data is not copied through the normal Android backup flow.
- Cleartext HTTP traffic is disabled; the app uses the device's direct network connection and TDLib.
- Screenshot and screen-recording capture are blocked with Android's `FLAG_SECURE`, including sensitive app snapshots in the recent-apps screen.
- Optional in-app lock uses AndroidX BiometricPrompt. On Android 11 and newer it accepts supported biometrics or the device PIN/password/pattern; on older Android versions it requires an enrolled biometric. After returning to a locked app, the user explicitly taps Unlock; cancelling the system prompt leaves the lock screen in place. The enabled flag is stored in encrypted preferences.
- Optional read-receipt privacy setting prevents Iris from explicitly calling TDLib `ViewMessages` when opening a chat. This does not guarantee invisibility of read state in every Telegram scenario; server-side behavior remains controlled by Telegram and TDLib.
- Iris uses the official TDLib client rather than a custom implementation of Telegram's cryptography.

These controls improve local-device privacy, but they do not make Iris independently audited or equivalent to Telegram's full security program. A compromised or rooted device, malicious accessibility service, or someone with an unlocked device may still expose information. Secret Chats and server-side account protections remain governed by Telegram and TDLib.

## Network requirement: no VPN

Iris is intended to connect directly over the device's normal Wi-Fi or mobile-data connection, without requiring the user to enable a VPN. The app must not silently install, enable, or depend on a VPN.

Direct access can only work when Telegram's servers are reachable from the user's country, carrier, DNS resolver, and network. An app cannot guarantee access if an ISP or government blocks Telegram; Iris will not claim to bypass such restrictions. Network failures should be reported clearly rather than asking the user to enable a VPN as a built-in requirement.

## Telegram API credentials

Telegram requires an application API ID and API Hash. The app asks for these on first launch and stores them only in Android Keystore-backed encrypted preferences; API credentials are not injected into the APK at build time. Create them at https://my.telegram.org/apps and enter them only inside Iris. Do not put them in source code or send them in chat. Your phone number and Telegram login code are entered directly into the app and are sent to Telegram through TDLib.

## Build

GitHub Actions workflows:

- `.github/workflows/tdlib-android.yml` builds pinned official TDLib for Android using NDK r28b and OpenSSL 3.5.10 LTS. The current native build targets `arm64-v8a` for the user's ARM64 phone; other ABIs are not included.
- `.github/workflows/android-with-tdlib.yml` packages the resulting native libraries and Java bindings into the Iris APK.
- `.github/workflows/android.yml` is the earlier UI-prototype build and is not the release build.

## Planned implementation

- Continue protocol, reconnect, media, and multi-account regression testing against the pinned official TDLib version.
- Keep Telegram API credentials out of source control. Each user must supply their own API ID and API Hash from https://my.telegram.org/apps; never send login codes or account passwords to the developer.
- Add push notifications using a configured push provider, integrate VoIP calls/WebRTC, complete the original Telegram-style interface, and finish real-device validation.
- Add free customization and privacy options where Telegram’s API actually permits them. The current build includes adjustable message text size (12–22 sp), four Iris accent themes, a separate Telegram-style mode, compact chat rows, optional hidden previews, and a read-receipt preference, saved locally in encrypted preferences.
- Improve clear connection-state and retry handling for direct Wi-Fi/mobile connections.
- Test on real Android devices before describing a build as ready for daily use.


## Third-party notices

This product includes software developed by the OpenSSL Project. See `licenses/` for the applicable TDLib and OpenSSL license texts.
