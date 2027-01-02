# QiYan for Android

Native Kotlin and Jetpack Compose client for the QiYan v1 conversation API. This checkout targets Android 17 (API 37) and supports Android 8.0 and up.

<p>
<img src="docs/images/conversations.png" alt="QiYan and project sessions" width="29%">
<img src="docs/images/chat.png" alt="A conversation with a worker" width="29%">
<img src="docs/images/chat-dark.png" alt="The same conversation in dark mode" width="29%">
</p>

These Android 17 emulator screenshots use synthetic conversations. [Worker icons](docs/worker-icons.md) identify the provider even when the worker uses a different model.

The same APK works with every compatible QiYan server. You can pair without a Google account or a custom build. The operator can enable optional Google push on the server.

## Install

[Download the signed APK and its checksum](https://github.com/O123O/qiyan-android/releases/tag/v0.7.15). Verify the download with `sha256sum -c QiYan-0.7.15.apk.sha256` from the directory containing both files. To verify the signing certificate, run `apksigner verify --print-certs QiYan-0.7.15.apk` and compare its SHA-256 fingerprint with the release notes.

To check your installed app version and build number, open **Connection settings** from the Conversations screen. The pairing screen also shows them before you link your first server.

**Switching from a locally signed preview** requires uninstalling it first. That clears local settings and pairings. Confirm you can open each server's Web UI, revoke the old pairing and pair again after installation. Keep using the same signing key for future in-place updates.

For optional background push, the operator can [configure Firebase on the server](https://github.com/O123O/qiyan-bot/blob/main/docs/android.md#set-up-fcm-on-the-server). This guide includes the signing certificate SHA-1 for Google API key restrictions, a systemd drop-in and a delivery test. No custom APK or personal Firebase account is needed on the phone.

## Connect

For private Wi-Fi or VPN access, QiYan 1.13.0 and later includes a [phone-only HTTPS listener](https://github.com/O123O/qiyan-bot/blob/main/docs/android.md#phone-only-https). Android 0.7.2 and later can pin its certificate during pairing. See [private HTTPS pairing](docs/private-https.md) for the separate helper on older servers. The usual Web UI QR code works with Android-trusted HTTPS.

1. Run a [QiYan server 1.12.0 or later](https://github.com/O123O/qiyan-bot/blob/main/docs/android.md). Sign into the Web UI at an HTTPS origin the phone can reach. Keep the listener private. Upgrading from 0.2 clears the app's saved Web UI token on launch. Pair again using the new server.
2. In the Web UI open **Linked devices** and choose **Link a phone**. In the app tap **Scan QR code** or use **Enter pairing code** with the copied invitation. It expires after 60 seconds. Confirm the server address. Allow access to local addresses on Android 17 when needed.
3. Compare the code on both screens. If it matches, choose **Read only** or **Chat & worker controls** in the browser and approve within two minutes. Control access lets the phone instruct agents, upload files, preview project files and recent uploads, change goals and interrupt work.
4. Choose a name and color for this server or keep the defaults. Open QiYan for assistant chat or select a project session. Working sessions stay at the top in nickname order. The rest show the most recent replies first, with nickname order for ties. Older servers use last activity as an approximation. Use `@nickname message` from the assistant to address a worker. The target button controls project goals. The session card and chat show the goal status separately from worker activity. Blue means active, green means completed, red means blocked and amber marks a paused, pending or limited goal. The square stops current work. Trace appears for Cursor and Pi sessions.
5. Use **Linked devices** to revoke one phone or all phones. Access expires after 90 days without signing in. **Disconnect** in the app removes local keys and tries to unlink the device on the server. Revoke it in the browser if the phone was offline.

For servers paired with a pinned certificate on Wi-Fi or VPN, QiYan remembers the verified private IPv4 address for that server and network. A new verified HTTPS connection renews the in-memory address for 10 minutes. After an hour, the next connection requires a fresh lookup. Switching networks, rebooting or losing the connection unexpectedly also triggers a fresh lookup. QiYan still verifies the hostname and certificate. If **DNS failed** appears, check that the server advertises the paired hostname and that the Wi-Fi network allows multicast.

For USB development, keep the server on loopback and run `adb reverse tcp:9520 tcp:9520`. Open `http://127.0.0.1:9520` in the browser and pair as above. Substitute the actual listener port if necessary. Plain HTTP is limited to loopback.

## Use several servers

Tap the colored server name on **Conversations** and choose **Link another server**. Pair with the next server through its Web UI. Use the same menu to switch, check connection status or edit a name and color with the pencil. Names and colors stay on this phone. An existing 0.4 pairing appears as **Server 1**.

Swipe left or right on **Conversations** to cycle through linked servers in picker order. The last server wraps to the first and vice versa. With two servers, either direction switches to the other one. Double-tap the **Conversations** heading or the title of an open chat to see the server list. Swiping inside a chat leaves the server unchanged so you can scroll tables and code.

Each server has its own access, chats, drafts, muted conversations, quiet hours and push preferences. Switching preserves in-memory drafts while the app or monitor is running. **Disconnect** only removes the selected server. **Require unlock** and **Background monitoring** apply to all servers.

The selected server keeps retrying if it loses its connection. With monitoring off, other servers normally pause after five failed attempts to save battery. While the app is open, they keep retrying if they have a pending Google push registration, removal or notification settings change, or if Android cannot report network changes.

Select a paused server to retry immediately. Network changes can also trigger a retry, including switching a VPN from cellular to Wi-Fi. If only the server restarts, it can stay paused until you select it.

For simultaneous Google push, update all servers to support notification routing and configure the same Firebase Android app on each. Enable push separately for each server. If they use different Firebase apps, choose one for push and use background monitoring for the others. When several servers are linked, QiYan ignores older pushes without a server identifier.

## Notifications and privacy

Open the sliders on Conversations and choose **Enable notifications**. With the updated server, a final answer triggers one alert after five idle seconds. More work restarts the wait. Progress messages, tool calls and manual stops stay silent. Failures and permission denials can alert immediately. Tap a live alert or a detailed push to open its chat. A generic push opens the server’s conversation list. QiYan currently auto-declines blocked permissions, so there is no pending approval to accept.

In **Connection settings → Delivery**, choose a policy for this server.

| Mode | When your phone alerts |
| --- | --- |
| Automatic (default) | While away from the Web UI or after returning to your phone. The chat you're reading stays quiet. |
| Always | Even when you're working in the browser or reading that chat. |
| Phone session only | After you use this server on the phone, until you interact with the Web UI or the server restarts. |
| Off | No conversation alerts from this server. |

The Web UI goes idle when hidden, unfocused or unused for two minutes. You can let failures and permission blocks through while using the Web UI. Quiet hours and mutes still apply. Update the server and reload the Web UI to enable these features. Changing delivery preferences syncs on connection.

- **Google push alerts** works without a persistent connection. Notifications show the server name you chose and the worker. Tap to open that conversation, including when two servers have workers with the same name. Use Android 0.7.9 and server 1.15.0 or later for this to work without reply previews. If an older server omits the conversation mapping, tapping opens that server’s list.
- Google receives the installation ID, random pairing and event IDs, delivery metadata and an encrypted payload. The worker and any reply text are encrypted for this phone. Servers using the same Firebase app can recognize the same installation ID.
- **Rich notifications** adds up to 160 characters of the final reply. Choose this separately for each server. If you enabled previews before this change, turn them on again after upgrading. It works with both live and Google push alerts, including when **Require unlock** is on. Android and apps with notification access can read these excerpts.
- For a secure lock screen, set Android to **hide sensitive notification content**. QiYan supplies a [redacted notification](https://developer.android.com/develop/ui/compose/notifications/create-notification#lockscreenNotification) with the server and worker. Unlock the phone to see the reply. If Android allows sensitive content or the app can’t check that setting, QiYan requests that rich alerts stay hidden until unlock. Android and channel settings ultimately control visibility. Clear existing alerts before changing your system privacy settings.
- Enable **Background monitoring** for a persistent notification with current task status. The app keeps its VPN or HTTPS connection open after the activity closes. This costs battery. With monitoring off, QiYan stops streaming the conversation immediately when you leave. For up to 15 seconds on the same network, a quick return from the browser can reuse the current sign-in. With Google push enabled, while loading or with more than one page of chat, QiYan closes the socket immediately so push can take over or the server can resume your history. Otherwise it keeps the idle socket during this window. With app lock enabled, the socket closes immediately and quick return waits for a successful unlock. Leaving with the screen off or finishing the activity skips quick return. If restoring the socket takes more than a second or fails, QiYan shows the connection status. Send waits for the server to confirm the connection. Tap **Stop monitoring** to end the service.
- Recent alerts can catch up after a network interruption. Force-stopping the app, device restrictions, network loss or a server restart can delay or prevent delivery.
- On Android 12 and up with control access, reply to a detailed live alert or stop a single identified running task from the monitor when only one server is linked. These actions require device unlock. Use **Quiet hours**, individual conversation switches and Android's notification settings to control interruptions.
- On Android 11 and up with a secure screen lock, **Require unlock** gates the app behind biometrics or the device credential. If the system prompt disappears, tap **Unlock QiYan** to retry or **Use screen lock** for your device PIN, pattern or password. The app lock disables Reply and Stop task. You can still stop background monitoring. Tapping a notification still requires unlocking QiYan to read the conversation. The optional home screen widget shows task counts while connected.
- Paste up to four images into a draft from the clipboard or a compatible keyboard. Check the thumbnails and tap **×** to remove an image. **Send** uploads the original files with your optional message. The phone keeps unsent images in its private cache while the app process is running.
- Use **+** to choose an image or document. Confirm the upload before its server path is added to the draft. The limit is 32 MiB or the server limit, whichever is lower. A remote worker may not have access to the server's local files.

## Reading messages and files

- **Waiting for Cursor** or **Waiting for worker** means QiYan has your message and is waiting for the worker to take it. With a server that supports shared pending messages, you can see it on both Android and the Web UI, including after reconnecting. Sending it again could create a duplicate. The server keeps up to 20 pending messages per worker in memory. Restarting the server clears these indicators.
- Tap **2 subagents running** above the composer to expand the live list. Each row shows a task label and the model reported by Cursor or Pi with mypi. The list updates as work finishes. Older servers and providers that omit the model show **Model not reported**. Tap the count again to collapse it.
- With an updated server, opening a chat loads the six latest messages. Tap **Load older** for six more. Live messages continue to arrive while you read. Older servers keep their default page size. QiYan 1.14.0 or later supports smaller pages, precise reply timestamps and reuse of unchanged messages.
- When you leave a chat, QiYan keeps up to six completed messages in memory for quick reopening. The four most recent chats share a 5 MiB budget across servers. **Cached** means the server has yet to confirm the displayed messages. Recent previews are cleared when Android requests memory, a server is unlinked or the app process exits. QiYan never writes this chat cache to disk.
- Long-press text to select a passage. Use **Show message source** on an agent reply for exact Markdown or to select across blocks. **Copy message** copies the entire original message. Swipe wide tables, code blocks and display equations sideways.
- Common LaTeX math renders offline. Use `$...$` or `\(...\)` inline and `$$...$$` or `\[...\]` for display math. Large or unsupported formulas may appear as source.
- With control access and an updated server, tap a file path or Markdown link directly in a message, or use **Preview file** to enter a worker project path. Recent uploads also work in assistant chat. Long-press a file path, Markdown file link or image thumbnail for **Open**, **Copy path** and **Download**. Read-only users can copy paths without retrieving the file. Use **Download** to save a complete file without opening a viewer. For an unrecognized filename, enter its path in **Preview file** and tap **Download**. Formats without a preview require a server with streaming support. Recognized project images show thumbnails near their references. Tap to zoom. Links from a relayed worker reply ask for confirmation before opening that worker’s current project. The app never downloads external images automatically. Tap or long-press a web link to choose **Copy address** or **Open browser**. Copying a labeled link puts its destination on the clipboard.
- **HTML files** (`.html` and `.htm`) offer **Open browser**, **Copy path** and **View source**. If a report hangs in the default browser, use **Open with…** to select a different viewer. Only open trusted documents. A browser can run scripts and request external resources. QiYan shares a temporary read-only copy of the file, without server credentials or adjacent project files. If your default browser cannot open local HTML, choose an installed HTML viewer. Server 1.15.0 supports complete HTML up to 4 MiB. Earlier servers may only provide the first 128 KiB. Incomplete files open as source only.
- Text previews show up to 128 KiB. Markdown opens rendered inside QiYan. Tables load as you scroll, and long tables repeat their column headings. Tap **Show source** to see the original text. Common code files have lightweight syntax highlighting and horizontal scrolling. PDFs open a page at a time on Android 9 and newer. On earlier versions use **Save a copy**. The same action saves complete files, including supported office documents and archives, to a location you choose. For a truncated text preview, use **Save full file** on a server with streaming support.
- **Large files** stream from QiYan server 1.16.0 or later up to the configured device file limit (`ATTACHMENT_MAX_BYTES`, 20 MiB by default). The app keeps transfers up to 4 MiB in memory and streams larger ones into temporary private storage. HTML and PDF viewers need a file handle and reuse the downloaded file when available. Closing the preview cancels the transfer. Older servers keep the previous 4 MiB binary limit or their smaller configured limit.

## Build

Use JDK 17, Android SDK platform 37.0 and Build Tools 36.0.0 or the versions provisioned by the Android Gradle plugin. Set `JAVA_HOME` and `ANDROID_HOME` in your shell. The wrapper pins Gradle 9.3.1.

```sh
./gradlew testDebugUnitTest lintDebug assemblePreview
adb install -r app/build/outputs/apk/preview/app-preview.apk
```

The APK contains no project-specific Firebase settings. The build ignores local `google-services.json` files. Operators who want Google push can [configure their own Firebase project on the server](https://github.com/O123O/qiyan-bot/blob/main/docs/android.md#set-up-fcm-on-the-server). Keep the service account key on the server.

After pairing, enable **Google push alerts** in connection settings on a phone with Google Play services. If you upgrade from a project-specific build, reconnect and enable push again. When the server's Firebase settings change the app clears its previous registration and asks you to opt in again. Older servers without Android settings still support direct notifications and monitoring.

The optimized preview uses the local debug signing key. GitHub releases use a dedicated release key. The two builds cannot update each other in place.

## Reproduce the app test

Use a disposable emulator. The test changes local app settings and disconnects the app. The fixture runs the real HTTP and WebSocket server with a synthetic registry, message records, worker events and control handlers. It requires no bot credentials. Run the following from the sibling server checkout with Node 24 or newer and its dependencies installed.

```sh
QIYAN_TEST_SECOND_SERVER=1 node --import tsx tests/client-api/fixture-server.ts
```

In a second terminal inside this project, with just the test emulator connected, run

```sh
adb reverse tcp:18765 tcp:18765
adb reverse tcp:18766 tcp:18766
./gradlew connectedDebugAndroidTest
adb reverse --remove tcp:18765
adb reverse --remove tcp:18766
```

On a disposable AOSP emulator with Android HTML Viewer, add `-Pandroid.testInstrumentationRunnerArguments.htmlViewer=1` to the Gradle command to open a synthetic report in a separate app. That test checks the shared file through the final heading after 5 MiB of padding. On an emulator with Chrome set as the default and first-run setup complete, use `-Pandroid.testInstrumentationRunnerArguments.chrome=1` instead. The Chrome tests verify the final heading on screen for both the streamed report and a 15 MiB local document. Use the matching server fixture for the large-file tests.

Stop the fixture with Ctrl+C. The instrumentation flow covers pairing, fingerprint confirmation, revocation, read-only enforcement, Keystore identity and reconnect, session search, paging, draft preservation through activity recreation, sending, streamed replies, notification delivery, inline replies, monitoring, quiet hours, muting, an image upload, traces, setting a goal, assistant chat and sign-out. Other flows check image paste and removal, inline link taps, text, code, image, Markdown and PDF previews, external link confirmation, math rendering, horizontal scrolling, scroll position across source toggles and full and partial clipboard copies. The multi-server flow pairs two servers with the same worker name, switches between them, checks independent drafts and alerts, opens a notification and revokes one pairing. The receiver test injects a synthetic event locally. To check live delivery, use a test project and paired phone, enable Google push, turn monitoring off, close the app and trigger a task completion. Check the server and worker name and confirm that tapping opens the right chat without a message preview. With rich notifications enabled, repeat while the phone is unlocked and verify a long test reply ends in an ellipsis. JVM tests cover invitation parsing, notifications, the reducer and shared examples. See [design and limits](docs/design.md).
