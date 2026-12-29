# QiYan for Android

Native Kotlin and Jetpack Compose client for the QiYan v1 conversation API. This checkout targets Android 17 (API 37) and supports Android 8.0 and up.

<p>
<img src="docs/images/conversations.png" alt="QiYan and project sessions" width="29%">
<img src="docs/images/chat.png" alt="A conversation with a worker" width="29%">
<img src="docs/images/chat-dark.png" alt="The same conversation in dark mode" width="29%">
</p>

These Android 17 emulator screenshots use synthetic conversations.

## Connect

1. Run a [QiYan server with the v1 API](https://github.com/O123O/qiyan-bot/blob/main/docs/development/client-api-running.md). The server and the Web UI share a listener and owner token. The original design branch without the new server changes cannot serve this app.
2. Open QiYan on your phone. Enter the Web UI origin, for example `https://qiyan.example.org`. Leave out any path, query string and token. Paste the contents of `<QIYAN_HOME>/data/web-token` in the separate token field. Keep this token private. It grants access to the entire Web UI, including shell commands.
3. On Android 17, allow nearby devices for access to local addresses. Use HTTPS or a trusted VPN. HTTP carries the token and chat in clear text. Never expose the listener to the public internet.
4. Open QiYan for assistant chat or select a project session. Use `@nickname message` from the assistant to address a worker. The target button controls project goals. The square stops current work. Trace appears for Cursor and Pi sessions. Tap the sliders on the conversation list to enable notifications or disconnect and remove saved credentials.

For a phone connected to a development machine through USB, keep the server on loopback and run `adb reverse tcp:9520 tcp:9520`. Use `http://127.0.0.1:9520` in the app. Substitute the actual listener port if necessary.

## Notifications and privacy

Open the sliders on Conversations and choose **Enable notifications**. Task completion, failure and permission denials appear in Android notifications. Tap an alert to open its chat. QiYan currently auto-declines blocked permissions, so there is no pending approval to accept.

- Enable **Background monitoring** for a persistent notification with current task status. The app keeps its VPN or HTTPS connection open after the activity closes. This costs battery. Tap **Stop monitoring** to end the service.
- Recent alerts can catch up after a network interruption. Force-stopping the app, device restrictions, network loss or a server restart can delay or prevent delivery. There is no third-party push service.
- On Android 12 and up, reply to a task alert or stop a single identified running task from the monitor. These actions require device unlock. Use **Quiet hours**, individual conversation switches and Android's notification settings to control interruptions.
- On Android 11 and up with a secure screen lock, **Require unlock** gates the app behind biometrics or the device credential. It hides names in notifications and disables quick actions. The optional home screen widget shows task counts while connected.
- Use **+** to choose an image or document. Confirm the upload before its server path is added to the draft. The limit is 32 MiB or the server limit, whichever is lower. A remote worker may not have access to the server's local files.

## Build

Use JDK 17, Android SDK platform 37.0 and Build Tools 36.0.0 or the versions provisioned by the Android Gradle plugin. Set `JAVA_HOME` and `ANDROID_HOME` in your shell. The wrapper pins Gradle 9.3.1.

```sh
./gradlew testDebugUnitTest lintDebug assemblePreview
adb install -r app/build/outputs/apk/preview/app-preview.apk
```

The optimized preview uses the local debug signing key. Reuse the same key for in-place updates. Distribution signing and store publication are separate.

## Reproduce the app test

Use a disposable emulator. The test changes local app settings and disconnects the app. The fixture runs the real HTTP and WebSocket server with a synthetic registry, message records, worker events and control handlers. It requires no bot credentials. Run the following from the sibling server checkout with Node 24 or newer and its dependencies installed.

```sh
node --import tsx tests/client-api/fixture-server.ts
```

In a second terminal inside this project, with just the test emulator connected, run

```sh
adb reverse tcp:18765 tcp:18765
./gradlew connectedDebugAndroidTest
adb reverse --remove tcp:18765
```

Stop the fixture with Ctrl+C. The instrumentation flow covers bad and valid tokens, encrypted storage, session search, paging, draft preservation through activity recreation, sending, streamed replies, notification delivery, inline replies, monitoring, quiet hours, muting, an image upload, traces, setting a goal, assistant chat and sign-out. JVM tests cover the client reducer and shared examples. See [design and limits](docs/design.md).
