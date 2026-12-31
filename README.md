# OfficeCam – Remote CCTV

Native Android app (Kotlin, Jetpack Compose, CameraX, WebRTC, Firebase) that turns one phone into
a camera and lets approved people watch it live from another.

## Modules

| Module    | Contents |
|-----------|----------|
| `app`     | Entry point, sign-in, mode selection, Firebase setup screen, push notifications |
| `core`    | Firebase setup, Firestore paths, WebRTC helpers, pairing codes, theme |
| `camera`  | Camera Device Mode: foreground service, CameraX capture, viewer approval |
| `viewer`  | Remote Viewer Mode: pairing (code/QR), live view, reconnection |
| `firebase`| Security rules, optional Cloud Function, rules tests |

## 1. Build

Requirements: JDK 17 or newer, Android SDK with platform 35 (Android Studio installs both).

```bash
./gradlew :core:testDebugUnitTest :app:assembleDebug
```

APK: `app/build/outputs/apk/debug/app-debug.apk`

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Requires Android 8.0 (API 26) or newer.

### Build on GitHub instead

Push this folder to a GitHub repository. The *Android* workflow (`.github/workflows/android.yml`)
runs the unit and rules tests, builds the APK and launches it on an emulator. Download the APK from
the run's **Artifacts**: `officecam-debug-apk`.

> **Status:** the debug APK builds, unit and security rules tests pass, and the app launches on an
> Android emulator without crashing. Sign-in, pairing and live video have not been tested end to end.

## 2. Configure Firebase

1. At <https://console.firebase.google.com> create a project.
2. **Add app → Android**, package name `com.officecam.app`. Download `google-services.json`.
3. **Authentication → Sign-in method**: enable **Email/Password**.
4. **Firestore Database**: create a database in production mode.
5. Deploy the security rules. Without this step nothing works.

   ```bash
   npm install -g firebase-tools
   ```
   ```bash
   firebase login
   ```
   ```bash
   cd firebase && firebase deploy --only firestore:rules --project YOUR_PROJECT_ID
   ```

   Or paste `firebase/firestore.rules` into **Firestore → Rules** and press **Publish**.
6. Give the app your configuration, either way:
   - **No rebuild:** open the app and paste the contents of `google-services.json` into the
     *Connect Firebase* screen, then close and reopen the app. Do this on each phone.
   - **Built in:** put the file at `app/google-services.json` and rebuild.

To change a pasted configuration, clear the app's storage in Android settings.

### Push notifications (optional)

Firebase Cloud Messaging tells the camera owner that a viewer wants to watch while the camera is
off. Sending needs server credentials, so it is done by a Cloud Function, which requires the
Blaze (pay as you go) plan. Streaming works without it.

```bash
cd firebase/functions && npm install && cd .. && firebase deploy --only functions --project YOUR_PROJECT_ID
```

## 3. Use it

1. **Camera phone:** sign in → *Camera device* → *Register device* → *Start streaming* and grant
   the camera and notification permissions.
2. Press *Generate pairing code*.
3. **Viewer phone:** sign in (any account) → *Remote viewer* → type the code or scan the QR → *Pair*.
4. **Camera phone:** press *Approve* next to the viewer's email.
5. **Viewer phone:** press *Open*. Use *Start*, *Stop* and *Switch front/rear*.

*Remove* on the camera phone revokes a viewer immediately, including a live stream.

## 4. Networks and TURN

The app uses Google's public STUN server. That is usually enough on the same Wi-Fi. Across mobile
networks or strict office firewalls a direct connection often fails and you need a TURN relay
(for example your own `coturn`). Add to `local.properties` and rebuild:

```properties
turn.url=turn:turn.example.com:3478
turn.username=officecam
turn.password=change-me
```

These values are compiled into the APK and can be extracted from it. For production, issue
short-lived TURN credentials from a server.

## 5. Security and privacy

- Every read and write needs a signed-in user; `firebase/firestore.rules` enforces ownership.
- Pairing codes are random, single-use, expire after 10 minutes and cannot be listed.
- A code only creates a *pending* request. The camera owner must approve it.
- There are no video URLs. Video goes peer to peer (or via your TURN relay), encrypted with
  DTLS-SRTP. Nothing is recorded or stored. Audio is not captured.
- The camera starts only when someone at the phone presses *Start streaming*. It is never started
  by a push, a viewer, or a reboot. While active there is a persistent notification, an in-app
  status and Android's own camera indicator.
- Tell people in view that a camera is in use; laws on workplace surveillance vary.

Before wider release: restrict who can create accounts (Authentication → Settings), enable
Firebase App Check, require email verification, and sign a release build with your own key.

## Android permissions and service

| Declaration | Why |
|---|---|
| `CAMERA` | Streaming, and QR scanning. Requested at runtime. |
| `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_CAMERA` | `CameraStreamService` (`foregroundServiceType="camera"`, not exported) |
| `POST_NOTIFICATIONS` | The active-camera notification (Android 13+) |
| `WAKE_LOCK` | Keeps streaming with the screen off |
| `INTERNET`, `ACCESS_NETWORK_STATE` | Firebase and WebRTC |

## Connection recovery and errors

The viewer retries with exponential backoff (1 s to 30 s), waits 6 s for a brief drop to recover,
and reconnects when the camera comes back. A camera with no heartbeat for 150 s is shown as off.
Some manufacturers stop background apps aggressively; for long sessions keep the camera phone on
power and exclude OfficeCam from battery optimisation.

## Tests

Unit tests:

```bash
./gradlew :core:testDebugUnitTest
```

Security rules tests (Node 20+ and Java 21):

```bash
cd firebase/test && npm install && npm test
```

### Local testing without a Firebase project

Start the emulators, then on the debug build choose *Use local emulator* on the setup screen.
Host `10.0.2.2` reaches your computer from an Android emulator; use your computer's LAN address
from a real phone.

```bash
cd firebase && npx firebase-tools emulators:start --project demo-officecam
```

## Known limits of this MVP

- One stream of video per viewer, up to 4 viewers; no audio, recording or motion detection.
- No TURN server is bundled.
- Push notifications need the Cloud Function above.
