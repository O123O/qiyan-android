# Native client design

The activity hosts Compose screens. The activity and the optional monitoring service share one application-owned client per server. Stopping the activity closes all paired sockets unless the user enabled monitoring. With monitoring enabled, the app unsubscribes from the hidden conversation and continues listening for status and alerts. Only the selected server streams chat history. The last owner disposes the clients. A configuration change preserves the current socket, scrollable data and in-memory drafts. Drafts and history do not survive process death.

## Connection and credentials

Each pairing has a random UUID generated on the phone. The app uses it to select a client, a set of preferences and the destination of notification taps and replies. Each client owns its credentials, connection, conversation data and drafts. The original 0.4 pairing keeps its preference files and Keystore keys. A separate private index stores the active server, local names, colors and app-wide lock and monitoring choices.

The app accepts a single-use invitation for HTTPS or loopback and asks the user to verify the server address. Android Keystore generates a non-exportable P-256 signing key. The user compares its fingerprint with the browser before approving access. The phone signs a single-use server challenge for each new session. The resulting 15-minute bearer token stays in memory and travels in the Authorization header on HTTP and the WebSocket upgrade. The server enforces read or control permissions. Browser authentication is independent.

The app saves the origin, device ID, Keystore alias and access mode in private preferences. Upgrading from 0.2 removes the previous encrypted owner token and its key. Redirects and automatic HTTP retries are disabled. Sign-out for a server clears its key, notification settings, drafts, sockets and in-memory messages. The app does not log message bodies or tokens.

After a disconnect the app doubles its retry delay from one second to a base of 30 seconds for the visible server or five minutes for a background connection, with up to 20% jitter. The delay resets after 30 seconds of stable connectivity or when resuming a suspended connection. Only the current socket can update the view. A reconnect asks to resume the same subscription. Switching sessions or remapping a worker opens a fresh subscription. HTTP reads are associated with the timeline that initiated them. Failed or uncertain sends keep the draft and require a manual retry. An unchanged draft reuses the same message ID after a lost response. Editing the text or receiving an explicit rejection starts a new attempt.

## Protocol v1

The schema and examples in `protocol/` are pinned to the matching development checkout. No released protocol tag was available. Compare the two copies when changing the API.

```sh
cmp protocol/v1.schema.json ../qiyan-bot/assets/client-api/v1.schema.json
diff -ru protocol/fixtures ../qiyan-bot/tests/client-api/fixtures
```

The reducer keeps a map of rows and a set of older-page IDs. Updates use stable IDs and opaque order strings. Full or range resets commit at reset-end. A sequence gap reconnects with a clean subscription. The server chooses which live and durable rows correspond. Display updates coalesce for 16 ms. Plain text uses Compose, completed Markdown uses Markwon, and the lazy list renders visible rows. The reader can scroll back without following new messages and return with the down arrow.

## Notification lifecycle

Each server receives its delivery preference in hello. Once a server advertises presence support, the foreground activity reports interaction and renews its current conversation every 15 seconds. Background monitoring never claims foreground activity. The server filters completion events and applies routing before live delivery, replay or push. Android also checks the visible chat on receipt to cover races. A generic push lacks a conversation identifier, so that check requires a live event or a successfully decrypted preview.

The user can start and stop a special-use foreground service that keeps one private WebSocket open per linked server. The activity shares these connections. With multiple servers the monitor summarizes connectivity and tasks and omits the stop-task shortcut. No background polling job is used. Android can suspend networking or terminate the app. The server can replay up to 128 recent alerts for 30 minutes from an opaque cursor. A server restart clears replay. Muted and quiet-hour events also advance the cursor.

The universal APK has no Firebase project resources. After authentication the server can return four Android client values in the access response. The app validates them and builds FirebaseOptions at runtime. Only an opted-in device saves these settings in private preferences, bound to the current pairing. A cold start can restore that configuration before processing a background alert. Servers that share the same project, sender and Android app ID share one Firebase installation. Opting out or changing projects clears that pairing’s saved settings. Only the last opt-out queues unregistration and removes the default Firebase app. A new project requires fresh consent. Late registration callbacks are checked against the current registration attempt and installation. Incoming FCM data must match the stored sender.

Google push requires explicit opt-in. Automatic Firebase initialization is disabled. Registration uses the Firebase installation ID, and the app synchronizes this ID and muted conversation keys with the authenticated server. The server skips push after the socket handshake while it has heard from the client within 50 seconds. The socket pings every 30 seconds. If the installation ID changes when disconnected, the app makes a bounded attempt to update the server and reconciles settings on reconnect. By default the message data contains the event UUID and the pairing UUID in `route`. The receiver ignores unknown routes and accepts a missing route only with one linked server. It checks for duplicates and quiet hours within the selected pairing and posts a generic notification. Opening it reconnects to that server’s conversation list. Google can observe delivery timing and network metadata. Delivery can be delayed or lost, including during transitions between the socket and push.

Rich notifications are a separate opt-in. The phone imports a per-device AES-256 key from the private push registration response into Android Keystore. The server retains this key in the private device registry. An FCM alert can include a padded AES-GCM envelope bound to the paired device and event. It holds the conversation key, task status and an optional 160-character excerpt. The phone verifies and decrypts it before displaying details. Missing or invalid envelopes fall back to a generic alert. A locked device at delivery or the app lock suppresses previews. Android receives a generic public version for notification redaction. The OS and apps with notification access can see displayed text. Disabling previews removes the local key and the next successful settings sync removes the server key.

Pending intents target private components and expire when credentials are cleared. Only direct reply uses a mutable pending intent for Android RemoteInput. Actions require an unlocked device and send mapping and turn guards to the server. An unconfirmed action asks the user to inspect the conversation. App lock gates the UI and removes notification actions. It does not wrap the connection key because the monitoring service needs that key while the screen is locked.

## Messages and files

Markwon renders styled text and lightweight code highlighting. Compose displays scrollable tables, fenced code and display math. [Compose Latex](https://github.com/huarangmeng/latex) renders on the device. Plain paragraphs use its inline content API. Paragraphs with Markdown styles use native image spans over the original formula text. Source mode preserves the complete reply in one selectable view. Formula size, nesting and block counts are bounded. This is a subset of TeX.

A confirmed upload uses the Web UI upload endpoint. Control devices preview project files and recent uploads through the [conversation API](https://github.com/O123O/qiyan-bot/blob/main/docs/development/client-api-running.md#file-previews). Keep secrets out of projects accessible to those devices. Each preview is tied to a server, conversation and mapping. The app delays thumbnail requests until a row stays composed in the foreground, limits thumbnail downloads to two at a time, downsamples images and keeps an 8 MiB memory cache. External HTTP and HTTPS links require confirmation. Android handles them without QiYan authentication headers.

PDF pages render on demand in an isolated service on Android 9 and later. Downloads use the system document picker and require user action. General file management, Git and shell commands stay in the browser. Session capabilities such as traces and goal actions depend on the provider. Store distribution requires separate signing and review of the foreground service use.
