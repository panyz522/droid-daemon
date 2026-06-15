# Droid Daemon

Android app that monitors incoming SMS on **both SIM cards** of a dual-SIM phone
(target: Samsung Galaxy A16) and forwards each message to a **Discord channel**
via a Discord bot. It runs in the background as a foreground service and is
designed to keep working while the phone is plugged in and idle for long periods.

See [doc/design.md](doc/design.md) for the full design.

## Features

- Forwards SMS from **SIM 1 and SIM 2** with per-SIM labeling and color-coded
  Discord embeds.
- **Manual per-SIM aliases** (set in the app) shown in the Discord message title.
- Durable **outbox** (SQLite) + WorkManager: messages survive no-network,
  reboots, and process death, with retry/backoff.
- **Background longevity:** foreground service, battery-optimization exemption,
  boot/power auto-start, and a periodic watchdog.
- Simple settings screen with a **Test** button.

## Requirements

- A dual-SIM Android phone (developed against Android 15 / One UI on Galaxy A16).
- A Discord **bot** (token + target channel ID). See
  [Discord bot setup](#discord-bot-setup) below.
- For building: JDK 17+ (the bundled Android Studio JBR works) and the Android
  SDK.

## Build

From the project root:

```powershell
# Point at a JDK (Android Studio bundles one) and build the debug APK
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
$env:PATH = "$env:JAVA_HOME\bin;$env:PATH"
.\gradlew.bat :app:assembleDebug
```

The APK is produced at:

```
app\build\outputs\apk\debug\app-debug.apk
```

## Install (debug build)

The debug build is fine for personal use on your own device.

### Option A — Install over USB (recommended)

1. On the phone, enable **Developer options**: Settings → About phone → Software
   information → tap **Build number** 7 times.
2. Settings → Developer options → enable **USB debugging**.
3. Plug the phone into the PC and accept the "Allow USB debugging?" prompt.
4. Confirm the device is detected:

   ```powershell
   & "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" devices
   ```

5. Build and install in one step:

   ```powershell
   $env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
   $env:PATH = "$env:JAVA_HOME\bin;$env:PATH"
   .\gradlew.bat :app:installDebug
   ```

### Option B — Sideload the APK

1. Build the APK (see [Build](#build)).
2. Transfer `app\build\outputs\apk\debug\app-debug.apk` to the phone (USB, Drive,
   email, etc.), tap it in a file manager, and allow "Install unknown apps".

   Or install via adb:

   ```powershell
   & "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" install -r "app\build\outputs\apk\debug\app-debug.apk"
   ```

> Reinstalling with `installDebug` / `install -r` keeps the same signature, so
> your saved settings persist across updates.

## First-run setup (on the phone)

1. Open the app, enter the **Bot token** and **Channel ID**.
2. Optionally set **SIM 1 / SIM 2 aliases** (shown in the Discord title).
3. Tap **Save**, then **Test** — a test message should appear in your channel.
4. Tap **Grant permissions** (SMS, phone state, notifications).
5. Tap **Disable battery optimization**.
6. Tap **Open app battery settings** and add the app to Samsung
   **Never sleeping apps** (Battery → Background usage limits).

## Discord bot setup

1. In the [Discord Developer Portal](https://discord.com/developers/applications),
   open your application → **Bot** → **Reset Token** → copy the token.
2. **OAuth2 → URL Generator**: scope **`bot`**, permissions **View Channels**,
   **Send Messages**, **Embed Links**. Open the generated URL and authorize the
   bot into your server.
3. Make sure the bot's role can **View Channel** + **Send Messages** in the
   target channel (check channel permissions if it's private).
4. Enable Discord **Developer Mode** (User Settings → Advanced), right-click the
   channel → **Copy Channel ID**.
5. Enter the token and channel ID in the app.

Test failures map to: **401** bad token, **403** missing channel permission,
**404** wrong channel ID / bot not in server.

## Notes

- The debug APK is signed with a debug key — suitable for personal sideloading,
  not for Play Store distribution (SMS-reading apps face strict review).
- The bot token is a secret; if it leaks, reset it in the Developer Portal.
