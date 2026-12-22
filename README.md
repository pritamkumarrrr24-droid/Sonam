# SON CAM

Consent-first, encrypted peer-to-peer live camera sharing for Android built with **Kotlin**, **Jetpack Compose (Material Design 3)**, **Firebase Authentication**, **Cloud Firestore**, and **WebRTC** (`io.getstream:stream-webrtc-android`).

## Core Security Principles
- **Explicit Consent Gate:** Cameras never activate automatically. Incoming requests start as `pending` and require the camera owner to review and explicitly approve before any SDP/ICE signaling or camera hardware capture is allowed.
- **DTLS-SRTP Encrypted Media:** All WebRTC video and audio streams are encrypted peer-to-peer using DTLS-SRTP.
- **Strict Zero-Trust Rules:** Firestore security rules (`firestore.rules`) isolate private user profiles, prevent directory scraping, require participant membership on every read/write, lock `rejected`/`ended` sessions as terminal states, and block ICE candidate exchange before approval.
- **Instant Revocation:** Either participant can reject a request or tap **End Sharing** to immediately revoke access, terminate the WebRTC peer connection, and release the camera.

## Architecture Overview
- `app/src/main/java/com/example/auth/GoogleAuthHelper.kt` — Jetpack Credential Manager Google Sign-In (`GetSignInWithGoogleOption` + silent startup check + `NonCancellable` sign-out).
- `app/src/main/java/com/example/data/SonCamModels.kt` — `@Keep` / `@IgnoreExtraProperties` Firestore models (`UserProfile`, `DirectoryEntry`, `CameraSession`, `IceCandidateRecord`) and deterministic `SC-XXXXXX` User ID generator.
- `app/src/main/java/com/example/data/SonCamRepository.kt` — Authenticated Firestore CRUD, real-time `snapshots()` listeners, directory lookup by share ID, and WebRTC signaling methods.
- `app/src/main/java/com/example/webrtc/WebRtcEngine.kt` — Stream WebRTC Android peer connection manager using Unified Plan, Google STUN servers, `Camera2Enumerator`, and explicit `startLocalCamera()` / `stopLocalCamera()` lifecycle.
- `app/src/main/java/com/example/ui/` — MVVM `SonCamViewModel` and Compose screens (`LoginScreen`, `HomeScreen`, `RequestsScreen`, `LiveVideoScreen`, `PrivacySettingsScreen`).

## Firebase Setup
This project is pre-configured with `app/google-services.json` and `app/src/main/res/values/firebase_applet_config.xml` (database ID: `ai-studio-android-soncam-42305036-2cb5-45d4-9c75-a43980a3220b`).

If connecting to a new Firebase project manually:
1. Create a Firebase project in the Firebase Console.
2. Add an Android app with package name `com.aistudio.soncam.chtyks` and register your debug/release SHA-1 and SHA-256 fingerprints.
3. Download `google-services.json` into `app/`.
4. Enable **Google** sign-in under **Authentication → Sign-in method**.
5. Create a Firestore database and deploy `firestore.rules` (note: update `R.string.firestore_database_id` if using a different named database).

## WebRTC Signaling Flow
1. Viewer looks up a peer's `SC-XXXXXX` code in `/directory/{shareCode}` and creates a `pending` document in `/sessions/{sessionId}`.
2. Host opens **Requests → Review Consent**, chooses whether to allow microphone audio, and approves (`status: "approved"`, `consentTimestamp: serverTimestamp()`).
3. Host opens **Live Video** and explicitly taps **Start Camera** (prompting Android runtime `CAMERA` permission). `WebRtcEngine` creates an SDP Offer and writes `offerSdp` to `/sessions/{sessionId}`.
4. Viewer receives `offerSdp`, sets remote description, creates an SDP Answer, and writes `answerSdp`.
5. Both peers exchange trickle ICE candidates via `/sessions/{sessionId}/candidates/{candidateId}` (strictly enforced by rules to require `status in ['approved', 'active']`).
6. For production NAT traversal across strict corporate/carrier firewalls, configure your own TURN server in `WebRtcEngine.iceServers`.

## Build & Verify
- **Run Firestore security rule tests:**
  ```bash
  FIRESTORE_EMULATOR_HOST="127.0.0.1:8085" node --test firestore.test.js
  ```
- **Build Debug APK:**
  ```bash
  ./gradlew :app:assembleDebug
  ```
  Output: `app/build/outputs/apk/debug/app-debug.apk`
- **Build Release APK (with configured upload keystore):**
  ```bash
  ./gradlew :app:assembleRelease
  ```
