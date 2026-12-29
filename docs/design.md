# Native client design

The activity hosts Compose screens. The activity and the optional monitoring service share one application-owned client. The last owner releases its ViewModel store and closes the socket. A configuration change preserves the current socket, scrollable data and in-memory drafts. Drafts and history do not survive process death.

## Connection and credentials

The app accepts a single-use invitation for HTTPS or loopback and asks the user to verify the server address. Android Keystore generates a non-exportable P-256 signing key. The user compares its fingerprint with the browser before approving access. The phone signs a single-use server challenge for each new session. The resulting 15-minute bearer token stays in memory and travels in the Authorization header on HTTP and the WebSocket upgrade. The server enforces read or control permissions. Browser authentication is independent.

The app saves the origin, device ID, Keystore alias and access mode in private preferences. Upgrading from 0.2 removes the previous encrypted owner token and its key. Redirects and automatic HTTP retries are disabled. Sign-out clears the key, notification settings, drafts, sockets and in-memory messages. The app does not log message bodies or tokens.

After a disconnect the app backs off from one to thirty seconds. Only the current socket can update the view. A reconnect asks to resume the same subscription. Switching sessions or remapping a worker opens a fresh subscription. HTTP reads are associated with the timeline that initiated them. Failed or uncertain sends keep the draft and require a manual retry.

## Protocol v1

The schema and examples in `protocol/` are pinned to the matching development checkout. No released protocol tag was available. Compare the two copies when changing the API.

```sh
cmp protocol/v1.schema.json ../qiyan-bot/assets/client-api/v1.schema.json
diff -ru protocol/fixtures ../qiyan-bot/tests/client-api/fixtures
```

The reducer keeps a map of rows and a set of older-page IDs. Updates use stable IDs and opaque order strings. Full or range resets commit at reset-end. A sequence gap reconnects with a clean subscription. The server chooses which live and durable rows correspond. Display updates coalesce for 16 ms. Plain text uses Compose, completed Markdown uses Markwon, and the lazy list renders visible rows. The reader can scroll back without following new messages and return with the down arrow.

## Notification lifecycle

The user can start and stop a special-use foreground service that keeps one private WebSocket open. It shares the activity's connection. No background polling job is used. Android can suspend networking or terminate the app. The server can replay up to 128 recent alerts for 30 minutes from an opaque cursor. A server restart clears replay. Muted and quiet-hour events also advance the cursor.

Google push requires explicit opt-in. Automatic Firebase initialization is disabled. Registration uses the Firebase installation ID, and the app synchronizes this ID and muted conversation keys with the authenticated server. The server skips push when a device socket is open. A disconnected device receives only an opaque event UUID in the message data. The receiver deduplicates this against recent alerts, checks quiet hours and posts a generic notification. Opening it reconnects to the conversation list. Google can observe delivery timing and network metadata. Delivery can be delayed or lost, including during transitions between the socket and push.

Pending intents target private components and expire when credentials are cleared. Only direct reply uses a mutable pending intent for Android RemoteInput. Actions require an unlocked device and send mapping and turn guards to the server. An unconfirmed action asks the user to inspect the conversation. App lock gates the UI and removes notification actions. It does not wrap the connection key because the monitoring service needs that key while the screen is locked.

## Scope

Code blocks use lightweight keyword and diff highlighting. The document picker grants access to an individual file for a confirmed upload using the existing Web UI endpoint. No arbitrary links or remote images are loaded from Markdown. File management, Git, shell commands and remote file previews stay in the browser. Session capabilities such as traces and goal actions depend on the provider. Store distribution requires separate signing and review of the foreground service use.
