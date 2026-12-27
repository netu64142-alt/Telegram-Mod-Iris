# Telegram Mod Iris

An Android Telegram client project built with Kotlin and Jetpack Compose.

## Current status

This repository currently contains an early UI prototype and a GitHub Actions workflow for building a debug APK. It is **not yet a working Telegram client**: real account authorization, chat synchronization, sending messages, media transfers, and push notifications still require TDLib integration and testing.

## Network requirement: no VPN

Iris is intended to connect directly over the device's normal Wi-Fi or mobile-data connection, without requiring the user to enable a VPN. The app must not silently install, enable, or depend on a VPN.

Direct access can only work when Telegram's servers are reachable from the user's country, carrier, DNS resolver, and network. An app cannot guarantee access if an ISP or government blocks Telegram; Iris will not claim to bypass such restrictions. Network failures should be reported clearly rather than asking the user to enable a VPN as a built-in requirement.

## Build

GitHub Actions workflow: `.github/workflows/android.yml`

It builds a debug APK and uploads it as the `Iris-debug-apk` artifact when the workflow runs successfully.

## Planned implementation

- Integrate the official Telegram Database Library (TDLib) for the Telegram protocol and local data storage.
- Keep Telegram API credentials out of source control.
- Implement authorization, chats, messages, media, notifications, and account settings.
- Add clear connection-state and retry handling for direct Wi-Fi/mobile connections.
- Test on real Android devices before describing a build as ready for daily use.
