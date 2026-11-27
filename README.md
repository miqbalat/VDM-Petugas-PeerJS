# VDM Petugas Android · PeerJS Cloud

Android native microphone client for the supplied Virtual Digital Mixer HTML (PeerJS 1.5.4). The Operator HTML remains unchanged.

## Compatibility target

The supplied HTML creates:
- Operator peer ID: `vdm-<ROOM>`
- Petugas data connection using `peer.connect(..., { reliable: true })`
- Petugas media connection using `peer.call(..., stream, { metadata: { name } })`

This app mirrors that structure with two separate native WebRTC peer connections and PeerJS Cloud signaling:
- `https://0.peerjs.com:443/peerjs/id`
- `wss://0.peerjs.com:443/peerjs?key=peerjs&id=...&token=...&version=1.5.4`

The data connection announces `serialization: "json"`, which PeerJS supports. It exchanges the exact application messages used by the HTML: `mic`, `ping`, `pong`, `state`, and `kick`.

## Build

Requirements: Android Studio with JDK 17, Android SDK 35, Gradle 8.9 or compatible with AGP 8.7.3.

1. Open this folder in Android Studio.
2. Allow Gradle sync and dependency downloads.
3. Build > Build Bundle(s) / APK(s) > Build APK(s).
4. Debug APK output: `app/build/outputs/apk/debug/app-debug.apk`.

Or push to GitHub branch `main`, then open Actions > Build VDM Petugas APK. Download the `VDM-Petugas-APK` artifact.

## Run

1. Start the existing Operator HTML and note its Room ID.
2. Install the APK on the Petugas Android phone.
3. Grant microphone, Bluetooth (if prompted), and notification permissions.
4. Enter the same Room ID and the Petugas name.
5. Select the Bluetooth communication device if available, then tap HUBUNGKAN.
6. Keep the persistent VDM notification active while the mic session runs.

## Important implementation notes

- No Node.js server is required on the user's PC or hosting. Signaling uses PeerJS Cloud.
- WebRTC audio is peer-to-peer. This app currently uses the same two Google STUN servers configured in the supplied HTML. Networks with restrictive NAT/firewalls may require TURN, which would require adding matching TURN credentials to both clients.
- Android foreground microphone service requires the user to start the session while the app is visible and grant microphone permission. Some device vendors may still apply aggressive battery restrictions.
- Bluetooth route availability depends on the Android version, headset profile, and device firmware. The app exposes Android communication devices when the platform provides them.
- This project is a first integration build. It has not been compiled or exercised against a live PeerJS Cloud room in this environment. Validate it with the actual Operator page and target Android devices before operational use.
