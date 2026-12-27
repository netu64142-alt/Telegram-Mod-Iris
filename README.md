# Telegram Mod Iris

An Android Telegram client project built with Kotlin and Jetpack Compose.

## Current status

The app now has an initial integration layer for the official TDLib Java client, including phone/code/password authorization, chat synchronization, chat history, and text sending. The native TDLib Android libraries are built separately by the pinned workflow and then packaged into an APK. This integration is still under build and device testing; media transfers, push notifications, calls, and a complete feature set are not yet finished.

## Network requirement: no VPN

Iris is intended to connect directly over the device's normal Wi-Fi or mobile-data connection, without requiring the user to enable a VPN. The app must not silently install, enable, or depend on a VPN.

Direct access can only work when Telegram's servers are reachable from the user's country, carrier, DNS resolver, and network. An app cannot guarantee access if an ISP or government blocks Telegram; Iris will not claim to bypass such restrictions. Network failures should be reported clearly rather than asking the user to enable a VPN as a built-in requirement.

## Telegram API credentials

Telegram requires an application API ID and API Hash. The app asks for these on first launch if they are not provisioned by a secure build configuration. Create them at https://my.telegram.org/apps and enter them only inside Iris. Do not put them in source code or send them in chat. Your phone number and Telegram login code are entered directly into the app and are sent to Telegram through TDLib.

## Build

GitHub Actions workflow: `.github/workflows/android.yml`

It builds a debug APK and uploads it as the `Iris-debug-apk` artifact when the workflow runs successfully.

## Planned implementation

- Complete and validate the official Telegram Database Library (TDLib) integration for the Telegram protocol and encrypted local data storage.
- Keep Telegram API credentials out of source control. Each user must supply their own API ID and API Hash from https://my.telegram.org/apps; never send login codes or account passwords to the developer.
- Implement authorization, chats, messages, media, notifications, and account settings.
- Add clear connection-state and retry handling for direct Wi-Fi/mobile connections.
- Test on real Android devices before describing a build as ready for daily use.


## Third-party notices

This product includes software developed by the OpenSSL Project for use in the OpenSSL Toolkit (http://www.openssl.org/). This product includes cryptographic software written by Eric Young (eay@cryptsoft.com). See `licenses/` for the applicable TDLib and OpenSSL license texts.
