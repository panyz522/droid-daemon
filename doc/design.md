# Droid Daemon — Dual-SIM SMS to Discord Forwarder

## 1. Overview

Droid Daemon is an Android application that monitors incoming SMS messages from
**both SIM cards** of a dual-SIM phone (target device: **Samsung Galaxy A16**)
and forwards each message to a **Discord channel** via a **Discord bot**
(Bot API + REST). It is designed to run reliably in the background for long
periods while the phone is plugged in, surviving Doze mode, app standby, and OEM
(Samsung) battery optimizations.

### Goals
- Capture every incoming SMS on **SIM 1 and SIM 2** with correct SIM attribution.
- Forward message content + metadata to a configured Discord channel.
- Run continuously in the background; auto-start after reboot.
- Be resilient to no-network conditions (queue + retry).
- Minimal, simple UI for configuration and status.

### Non-Goals
- MMS / RCS handling (v1 is SMS text only; long/multipart SMS supported).
- Multi-device fleet management.

> **Two-way note:** Using a bot (instead of a webhook) makes future two-way
> control possible (e.g. issue commands from Discord). v1 still forwards SMS
> **one-way** to Discord; the bot transport simply replaces the webhook and
> leaves the door open for a later gateway-based command channel.

---

## 2. Target Device & Platform Constraints

| Item | Value |
|------|-------|
| Device | Samsung Galaxy A16 (4G/5G) |
| OS | Android 14 / 15 (One UI 6/7) |
| SIM config | Dual SIM (2 physical or 1 physical + 1 eSIM) |
| Project minSdk | 35 (Android 15) |
| Project targetSdk | 36 |
| Language | Kotlin |
| Build | Gradle Kotlin DSL, AGP 9.2.1 |

> **Note on minSdk:** The current `app/build.gradle.kts` sets `minSdk = 35`.
> The Galaxy A16 ships with Android 14 (API 34) and updates to 15 (API 35).
> Keeping `minSdk = 35` is fine if the device is on Android 15. If you want to
> run on the shipped Android 14 build, lower `minSdk` to `34`.

### Key platform challenges
1. **SMS permission policy** — `RECEIVE_SMS` / `READ_SMS` are restricted
   permissions. Sideloaded/dev builds work; Play Store distribution would need a
   declaration. This app is intended for **personal sideload use**.
2. **Background execution limits** — Android Doze + Samsung's aggressive battery
   manager will kill background work. Mitigated with a foreground service,
   battery-optimization exemption, and WorkManager retries.
3. **Dual-SIM APIs** — `SubscriptionManager` is required to map an incoming SMS
   to its SIM slot/subscription.

---

## 3. High-Level Architecture

```mermaid
flowchart TD
    A[Incoming SMS<br/>SIM1 / SIM2] -->|android.provider.Telephony.SMS_RECEIVED| B[SmsReceiver<br/>BroadcastReceiver]
    B --> C[Resolve SIM slot<br/>SubscriptionManager]
    C --> D[Enqueue message<br/>Room DB outbox]
    D --> E[ForwardWorker<br/>WorkManager]
    E -->|HTTPS POST<br/>Bot token auth| F[(Discord Bot REST API<br/>channels/messages)]
    G[ForegroundService<br/>keeps process alive] -.-> B
    H[BootReceiver] -->|on boot / power connect| G
    I[Settings UI] --> J[(DataStore prefs)]
    J --> E
    J --> G
```

### Components
| Component | Responsibility |
|-----------|----------------|
| `SmsReceiver` | `BroadcastReceiver` for `SMS_RECEIVED_ACTION`. Parses PDUs, resolves SIM, writes to outbox DB. |
| `SimResolver` | Wraps `SubscriptionManager` to map subscriptionId → SIM slot / carrier label. |
| `MessageRepository` | Room-backed outbox; stores pending + sent messages. |
| `ForwardWorker` | `CoroutineWorker` that drains the outbox and POSTs to Discord, with retry/backoff. |
| `DiscordClient` | Thin HTTP client (OkHttp) that authenticates with the **bot token** and posts messages to the Discord REST API. |
| `MonitorService` | Foreground service that keeps the process resident and shows an ongoing notification. |
| `BootReceiver` | Restarts `MonitorService` on `BOOT_COMPLETED` and `ACTION_POWER_CONNECTED`. |
| `SettingsActivity` | UI to enter bot token + channel ID, toggle per-SIM forwarding, request permissions/exemptions, show status. |
| `SettingsStore` | `DataStore<Preferences>` for config (bot token, channel ID, per-SIM enable, format options). |

---

## 4. Detailed Design

### 4.1 SMS reception

Register a manifest `BroadcastReceiver` for the system broadcast:

```xml
<receiver
    android:name=".sms.SmsReceiver"
    android:exported="true"
    android:permission="android.permission.BROADCAST_SMS">
    <intent-filter android:priority="999">
        <action android:name="android.provider.Telephony.SMS_RECEIVED" />
    </intent-filter>
</receiver>
```

- Use `Telephony.Sms.Intents.getMessagesFromIntent(intent)` to parse PDUs.
- **Multipart SMS:** concatenate `messageBody` of all parts sharing the same
  originating address before forwarding.
- The SIM/subscription is provided in the intent extra
  `"subscription"` (a.k.a. `SubscriptionManager.EXTRA_SUBSCRIPTION_INDEX`) on
  modern Android. Fall back to `"slot"`/`"simSlot"` and `phone` extras for OEM
  variants.

> **Important:** This app does **not** need to be the default SMS app to *receive*
> SMS. `SMS_RECEIVED_ACTION` is delivered to all apps holding `RECEIVE_SMS`.
> `READ_SMS` is only needed if reading the SMS content provider history.

### 4.2 Dual-SIM resolution (`SimResolver`)

```kotlin
val subId = intent.getIntExtra("subscription", SubscriptionManager.INVALID_SUBSCRIPTION_ID)
val info = subscriptionManager.getActiveSubscriptionInfo(subId) // needs READ_PHONE_STATE
val slotIndex = info?.simSlotIndex      // 0 = SIM1, 1 = SIM2
val carrier   = info?.carrierName       // e.g. "Carrier A"
val label     = info?.displayName
```

- Requires `READ_PHONE_STATE` to read `SubscriptionInfo`.
- Cache the `subId → SimInfo` map and refresh on
  `SubscriptionManager.OnSubscriptionsChangedListener`.
- If resolution fails, still forward the message labeled `SIM ?` so nothing is
  lost.

### 4.3 Outbox & delivery (Room + WorkManager)

To guarantee delivery even with no network at receive time, persist first then
forward:

1. `SmsReceiver` writes a `PendingMessage` row to Room (status = `PENDING`).
2. Enqueue a unique `ForwardWorker` with a `NetworkType.CONNECTED` constraint.
3. `ForwardWorker` reads all `PENDING` rows, POSTs each to Discord, marks `SENT`
   (or increments `attempts` and returns `Result.retry()` with exponential
   backoff on failure).

`PendingMessage` schema:

| Column | Type | Notes |
|--------|------|-------|
| `id` | Long (PK) | auto |
| `sender` | String | originating address |
| `body` | String | full (concatenated) text |
| `simSlot` | Int | 0/1, -1 unknown |
| `carrier` | String? | carrier/display name |
| `receivedAt` | Long | epoch millis |
| `status` | String | PENDING / SENT / FAILED |
| `attempts` | Int | retry counter |

Why WorkManager + a foreground service together?
- **Foreground service** keeps the broadcast receiver's process warm so SMS are
  received promptly even in Doze.
- **WorkManager** handles durable, network-constrained, retried delivery and
  survives process death / reboots.

### 4.4 Discord forwarding (`DiscordClient`)

Use a **Discord bot** and post via the **REST API** (no gateway connection is
required just to *send* messages — a persistent WebSocket would be wasteful on a
background phone app):

`POST https://discord.com/api/v10/channels/{channelId}/messages`

Headers:
```
Authorization: Bot <BOT_TOKEN>
Content-Type: application/json
User-Agent: DroidDaemon (https://example.com, 1.0)
```

Body:
```json
{
  "embeds": [{
    "title": "SMS — SIM 2 (Carrier B)",
    "description": "<message body>",
    "fields": [
      { "name": "From", "value": "+1xxxxxxxxxx", "inline": true },
      { "name": "Received", "value": "2026-06-14 13:05:22", "inline": true }
    ],
    "color": 5814783
  }]
}
```

**Bot setup (one-time, in the Discord Developer Portal):**
1. Create an application → add a **Bot** → copy the **bot token**.
2. Invite the bot to your server with the OAuth2 URL using scope `bot` and
   permissions **View Channels** + **Send Messages** (and **Embed Links**).
3. Enable *Developer Mode* in Discord, right-click the target channel →
   **Copy Channel ID**.
4. Enter the **bot token** and **channel ID** in the app's Settings screen.

Delivery details:
- Authenticate every request with the `Authorization: Bot <token>` header.
- Color-code SIM1 vs SIM2 for quick visual distinction.
- Respect Discord rate limits: on HTTP 429 read `retry_after` (and the
  `X-RateLimit-*` headers) and back off; the API is rate-limited **per route /
  per channel**.
- Truncate `description` to Discord's 4096-char embed limit (chunk if longer).
- The **bot token** is a high-value secret → store in `DataStore`, never log it,
  and treat leakage as full compromise of the bot.

> **Why a bot over a webhook?** A bot token is reusable across channels, can be
> permission-scoped per server, supports posting to any channel the bot can see,
> and enables a future **two-way command channel** (via the gateway or
> interactions) without changing transport. The trade-off is slightly more setup
> (token + invite) and stricter secret handling.

### 4.5 Background longevity strategy

This is the core requirement: *run in background when plugged in, not waking for
a long time.* Layered defenses:

1. **Foreground service** (`MonitorService`) with a persistent low-priority
   notification — exempt from background-start limits and far less likely to be
   killed.
   - Type: `dataSync` (Android 14+ requires a declared `foregroundServiceType`).
2. **Battery optimization exemption** — prompt the user with
   `ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` so Doze does not defer the app.
3. **Samsung-specific guidance** — One UI puts apps to "sleep". The Settings UI
   must instruct the user to:
   - Settings → Battery → Background usage limits → **Never sleeping apps** → add Droid Daemon.
   - Disable "Put unused apps to sleep" / "Adaptive battery" for this app.
4. **Auto-restart** — `BootReceiver` listens for `BOOT_COMPLETED` and
   `ACTION_POWER_CONNECTED` to (re)start `MonitorService`.
5. **Watchdog** — a periodic `WorkManager` job (every ~15 min, the platform
   minimum) verifies the service is alive and the outbox is drained; restarts as
   needed. This also covers the case where the process was killed.
6. **`while plugged in`** — Because the phone stays on charge, battery drain is a
   non-issue; we can keep the foreground service permanently resident.

```mermaid
sequenceDiagram
    participant Sys as Android System
    participant BR as BootReceiver
    participant Svc as MonitorService (FGS)
    participant Rx as SmsReceiver
    participant W as ForwardWorker
    participant D as Discord

    Sys->>BR: BOOT_COMPLETED / POWER_CONNECTED
    BR->>Svc: startForegroundService()
    Svc->>Svc: show ongoing notification
    Sys->>Rx: SMS_RECEIVED (SIM1/SIM2)
    Rx->>Rx: parse PDU + resolve SIM
    Rx->>W: persist + enqueue work
    W->>D: HTTPS POST (Bot token) /channels/{id}/messages
    D-->>W: 200 OK
    W->>W: mark SENT
```

---

## 5. Permissions

| Permission | Purpose | Type |
|-----------|---------|------|
| `RECEIVE_SMS` | Receive incoming SMS broadcasts | Runtime (dangerous) |
| `READ_SMS` | Optional: read existing/concatenated SMS from provider | Runtime (dangerous) |
| `READ_PHONE_STATE` | Resolve SIM slot / subscription info | Runtime (dangerous) |
| `INTERNET` | POST to Discord | Normal |
| `ACCESS_NETWORK_STATE` | WorkManager network constraint | Normal |
| `FOREGROUND_SERVICE` | Run the monitor service | Normal |
| `FOREGROUND_SERVICE_DATA_SYNC` | FGS type on Android 14+ | Normal |
| `RECEIVE_BOOT_COMPLETED` | Auto-start after reboot | Normal |
| `POST_NOTIFICATIONS` | Show the ongoing/foreground notification (Android 13+) | Runtime |
| `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | Prompt Doze exemption | Special |

Runtime permissions are requested on first launch via the Settings screen with
clear rationale dialogs.

---

## 6. UI (minimal)

Single `SettingsActivity` with:
- **Discord bot token** input (masked) + **channel ID** input + "Test" button
  (sends a test embed to the channel).
- **Per-SIM toggles**: forward SIM1 ✓ / SIM2 ✓ (shows detected carrier names).
- **Message format options**: include sender, include timestamp.
- **Status panel**: service running ✓/✗, last forwarded message time, pending
  count, last error.
- **Setup checklist** buttons: grant permissions, disable battery optimization,
  open Samsung "Never sleeping apps" settings.

---

## 7. Module / Package Layout

```
com.example.droiddaemon
├── App.kt                    // Application, WorkManager + notification channels init
├── sms/
│   ├── SmsReceiver.kt        // BroadcastReceiver
│   └── SimResolver.kt        // SubscriptionManager wrapper
├── service/
│   ├── MonitorService.kt     // Foreground service
│   └── BootReceiver.kt       // BOOT_COMPLETED / POWER_CONNECTED
├── data/
│   ├── PendingMessage.kt     // outbox row (plain data class)
│   ├── AppDatabase.kt        // SQLiteOpenHelper
│   └── MessageRepository.kt  // SQLite-backed outbox access
├── work/
│   ├── ForwardWorker.kt      // CoroutineWorker, drains outbox
│   └── WatchdogWorker.kt     // periodic service/outbox watchdog
├── discord/
│   ├── DiscordClient.kt      // OkHttp bot REST sender
│   └── DiscordResult.kt      // send outcome (success/retry/fatal/rate-limited)
├── settings/
│   ├── SettingsStore.kt      // DataStore
│   └── SettingsActivity.kt
└── util/
    └── Notifications.kt
```

---

## 8. Dependencies (`gradle/libs.versions.toml`)

| Library | Purpose |
|---------|---------|
| `androidx.work:work-runtime-ktx` | WorkManager durable delivery |
| `com.squareup.okhttp3:okhttp` | Discord bot REST HTTP client |
| `androidx.datastore:datastore-preferences` | Config storage |
| `org.jetbrains.kotlinx:kotlinx-coroutines-android` | Async |
| `androidx.lifecycle:lifecycle-service` | Foreground service helpers |
| `androidx.activity`, `androidx.constraintlayout`, `material` | Settings UI |

> **Build note:** AGP 9.2 provides **built-in Kotlin** — the
> `com.android.application` plugin compiles Kotlin directly, so no separate
> `kotlin-android` plugin is applied. The outbox uses a hand-written
> `SQLiteOpenHelper` (no Room / KSP) to keep the build free of annotation-
> processing plugins. `viewBinding` is enabled for the Settings screen.

---

## 9. Reliability & Edge Cases

| Case | Handling |
|------|----------|
| No network at receive | Persist to outbox; WorkManager forwards when connected. |
| Discord 429 rate limit | Honor `retry_after`, exponential backoff. |
| Multipart / long SMS | Concatenate parts; chunk >4096 chars into multiple embeds. |
| Duplicate broadcast | Dedupe by (sender, body, receivedAt±2s) hash. |
| SIM resolution fails | Forward labeled "SIM ?"; never drop the message. |
| Process killed by OEM | Watchdog WorkManager job + boot/power receivers restart it. |
| Reboot | `BootReceiver` restarts service; outbox replays unsent. |
| Bot token / channel ID invalid | "Test" button surfaces error (401/403/404); failed sends marked FAILED with reason. |

---

## 10. Security & Privacy

- SMS content is **personal data**. Forward only what the user enables.
- The **bot token** is a high-value secret (full control of the bot) — stored in
  DataStore, redacted from logs/UI, and never embedded in source/VCS. Rotate it
  in the Developer Portal if leaked.
- Scope the bot's server permissions to the minimum: **View Channels** +
  **Send Messages** (+ **Embed Links**).
- All transport is HTTPS (Discord enforces TLS).
- No analytics, no third-party servers other than Discord.
- App is intended for **personal sideloaded use**; Play Store distribution of
  SMS-reading apps requires Google's Permissions Declaration and likely would be
  rejected for this use case.

---

## 11. Testing Plan

- **Unit:** PDU parsing, multipart concatenation, SIM mapping, Discord payload
  formatting, retry/backoff logic.
- **Instrumented:** Room DAO, WorkManager (`TestDriver`), permission flows.
- **Manual on Galaxy A16:**
  1. Send SMS to SIM1 → verify Discord embed labeled SIM1 + correct carrier.
  2. Send SMS to SIM2 → verify SIM2 labeling.
  3. Airplane mode → send SMS → re-enable network → verify delayed delivery.
  4. Reboot device → verify service auto-starts and forwards.
  5. Leave plugged in idle overnight → send SMS at hour 8 → verify still
     forwarded (Doze + Samsung sleep survival).

---

## 12. Implementation Roadmap

1. Convert project to Kotlin; add Kotlin/KSP plugins and dependencies (§8).
2. Manifest: permissions, `SmsReceiver`, `MonitorService`, `BootReceiver` (§5, §4.1).
3. Room outbox (`data/`) + `MessageRepository`.
4. `SmsReceiver` + `SimResolver` (parse, resolve SIM, persist, enqueue).
5. `ForwardWorker` + `DiscordClient` (durable delivery).
6. `MonitorService` foreground service + notification channel.
7. `SettingsActivity` + `SettingsStore` (bot token + channel ID, per-SIM toggles, status, setup checklist).
8. Battery-optimization exemption + Samsung "never sleeping" guidance.
9. Watchdog periodic WorkManager job.
10. Test pass on Galaxy A16 (§11).
```
