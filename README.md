<div align="center">

#  PingPong

**Private, fast, and effortless messaging & calling for Android.**

Chat one-on-one or in groups, share photos and files, hop on direct voice and video calls, and move your chats to a new phone with a quick QR scan—all protected by **end-to-end encryption**.

<p>
  <a href="https://pingpong-a3df.onrender.com/"><img src="https://img.shields.io/badge/Live_Server-Render-46E3B7?style=for-the-badge&logo=render&logoColor=white" alt="Live Server" /></a>
  <a href="https://github.com/sifat5532/PingPong"><img src="https://img.shields.io/badge/Backend-PingPong-0F172A?style=for-the-badge&logo=github&logoColor=white" alt="Backend Repo" /></a>
  <a href="https://github.com/sifat5532/PingPong-Frontend"><img src="https://img.shields.io/badge/Android-PingPong--Frontend-6366F1?style=for-the-badge&logo=android&logoColor=white" alt="Frontend Repo" /></a>
</p>

<p>
  <img src="https://img.shields.io/badge/Version-1.0-2563EB?style=flat-square" alt="Version 1.0" />
  <img src="https://img.shields.io/badge/Android-8.0%2B_(API_26)-3DDC84?style=flat-square&logo=android&logoColor=white" alt="Android 8.0+" />
  <img src="https://img.shields.io/badge/Built_with-Kotlin_%26_Compose-7F52FF?style=flat-square&logo=kotlin&logoColor=white" alt="Kotlin & Jetpack Compose" />
  <img src="https://img.shields.io/badge/Privacy-End--to--End_Encrypted-0EA5E9?style=flat-square&logo=lock&logoColor=white" alt="End-to-End Encrypted" />
</p>

[Get Started](#getting-the-app) · [Features](#features) · [How to Use](#how-to-use) · [Privacy](#privacy--security) · [For Developers](#for-developers)

</div>

---

## Table of Contents

- [About PingPong](#about-pingpong)
- [Features](#features)
- [How to Use](#how-to-use)
- [Privacy & Security](#privacy--security)
- [Getting the App](#getting-the-app)
- [Permissions Explained](#permissions-explained)
- [For Developers](#for-developers)
- [Roadmap](#roadmap)
- [Contributing](#contributing)
- [License](#license)
- [Contributors](#contributors)

---

## About PingPong

**PingPong** is a modern Android messaging app designed around one simple idea: **your conversations belong only to you and the people you talk to.**

Whether you're catching up with a close friend, organizing plans in a group chat, sending photos and files, or jumping on a quick voice or video call, PingPong keeps everything fast, clean, and locked down with end-to-end encryption—without getting in your way.

### Links

| Resource | Link |
| :--- | :--- |
| 📱 **Android App (This Repo)** | https://github.com/sifat5532/PingPong-Frontend |
| ⚙️ **Backend Server** | https://github.com/sifat5532/PingPong |
| 🌐 **Live Server URL** | https://pingpong-a3df.onrender.com/ |

---

## Features

### 💬 Chat Your Way
- **Private 1-on-1 Chats** — Start a direct conversation in seconds by searching for a friend's name or username.
- **Group Chats** — Bring everyone together with custom group pictures, member management, admin promotion, and easy leave/remove controls.
- **Reactions** — Tap to react instantly with quick emojis (`👍`, `❤️`, `😂`, `😮`, `😢`) or open the full emoji picker.
- **Replies** — Quote any message directly so group and fast-moving chats stay easy to follow.
- **Forwarding** — Pass messages along to other friends or groups in just a couple of taps.
- **Edit Messages** — Caught a typo? Edit any message you sent within **10 minutes**.
- **Delete Messages** — Choose between **Delete for me** (removes it from your phone) or **Delete for everyone** (removes it for the whole chat).
- **Encrypted Media & Files** — Send up to 5 photos or files at once (up to 25 MB each), encrypted before they ever leave your device.

### 📞 Calls
- **Direct Voice Calls** — Clear 1-on-1 voice calls right inside the app, with full incoming call notifications.
- **Direct Video Calls** — Switch to face-to-face video in direct chats anytime.
- **Call History** — Keep track of recent calls in the dedicated **Calls** tab.

### ⚡ Real-Time & Smart Touch
- **Typing Indicators** — Know right away when someone is writing a reply.
- **Active Status** — See who's online right now or when they were last seen.
- **Delivery & Seen Ticks** — Instant visual feedback showing when a message is sent, delivered, and seen.
- **Push Notifications** — Get alerted for new messages and incoming calls even when the app is closed.
- **Light & Dark Mode** — Pick the look you prefer in your Profile tab (or follow your phone's system theme).

### 👤 Profile & Multi-Device
- **Custom Profile** — Add a profile picture, display name, username, and bio.
- **QR Code History Transfer** — Switching phones or adding another device? Scan a QR code from your logged-in phone to securely move your encrypted chat history over—no cloud backups required.
- **Up to 5 Devices** — Stay signed in across up to five devices at the same time.

---

## How to Use

1. **Create your account** — Open PingPong, tap Register, and pick a username.
2. **Make it yours** — Visit the **Profile** tab to upload a profile picture, write a short bio, and pick Light or Dark mode.
3. **Start chatting** — Search for a user to open a direct chat, or tap **New Group** to add friends and set a group photo.
4. **Interact with messages** — Press and hold any message to react, reply, forward, edit *(within 10 minutes)*, or delete *(for me / for everyone)*.
5. **Call a friend** — Open any direct chat and tap the phone or video icon to start a call *(voice and video calling are available for direct chats only)*.
6. **Move to a new device** — On your **existing phone**, open *Connect Device* to show a one-time QR code. On your **new phone**, scan that QR code from the login screen and your chat history transfers securely!

> **Tip:** Keep your existing phone open and connected to the internet during a history transfer so the handoff completes smoothly.

---

## Privacy & Security

You don't need to be a security expert to stay private on PingPong:

- **End-to-End Encrypted Messages:** Every text, reply, reaction, forward, edit, and delete is locked on your phone before it's sent and only unlocked on the recipient's device. Not even the PingPong server can read your chats.
- **Encrypted Photos & Files:** Attachments are encrypted in small chunks directly on your phone before upload—the server only holds scrambled data.
- **Protected Keys on Your Phone:** Your device's secret encryption keys are stored securely using **Android Keystore** and excluded from Android cloud backups.
- **Safe Device-to-Device Transfers:** When you scan a QR code to link a new device, your entire chat history is encrypted directly for the new phone using a one-time transfer code.
- **No Plaintext History in the Cloud:** Your messages live locally on your devices. The server only acts as a temporary relay until messages are delivered.

---

## Getting the App

### System Requirements
- **Android 8.0 (Oreo / API 26)** or newer
- Active internet connection

### Installing the APK
A prebuilt release APK is included in this repository at `app/release/PingPong v1.0.0.apk`.

1. Download or copy `PingPong v1.0.0.apk` to your Android phone.
2. Open the file and allow installation from your browser/file manager if prompted.
3. Launch **PingPong**, sign up (or link an existing device via QR code), and start chatting!

---

## Permissions Explained

PingPong only asks for the permissions needed to deliver its features:

| Permission | Why it's used |
| :--- | :--- |
| **Internet** | Sending and receiving encrypted messages, media, and calls |
| **Notifications** | Alerting you about new messages and incoming calls when the app is closed |
| **Microphone** | Direct voice and video calling |
| **Camera** | Direct video calls and scanning QR codes to link a new device |
| **Full-screen intent / Wake lock** | Showing incoming call screens promptly when your phone is locked |

---

## For Developers

If you'd like to build, run, or customize the Android client yourself, here's a quick overview.

### Tech Stack

| Area | Tools |
| :--- | :--- |
| **Language & UI** | Kotlin `2.2.10`, Jetpack Compose (Material 3), Navigation/State Flows |
| **Networking** | OkHttp `4.12.0` (REST + WebSockets) |
| **Encryption** | `lazysodium-android` (X25519 + XSalsa20-Poly1305 & XChaCha20-Poly1305 `secretstream`) + Android Keystore |
| **Calling** | `stream-webrtc-android` (WebRTC voice & video) |
| **QR Codes & Camera** | CameraX + ZXing (`zxing-core`) |
| **Push Notifications** | Firebase Cloud Messaging (Firebase BoM `34.7.0`) |
| **Local Storage** | On-device SQLite (`pingpong_schema_v1.sql`) |
| **Build Config** | Gradle Kotlin DSL (`minSdk = 26`, `targetSdk = 35`, Java 11) |

### Quick Build Setup

1. **Clone the repository**
   ```bash
   git clone https://github.com/sifat5532/PingPong-Frontend.git
   cd PingPong-Frontend
   ```

2. **Add backend URLs**  
   Copy `env.example.properties` to `env.properties` and point it to your backend server (or the live deployment):
   ```properties
   API_BASE_URL=https://pingpong-a3df.onrender.com
   WS_URL=wss://pingpong-a3df.onrender.com/ws
   ```
   *(For a local Android emulator running the backend on port `3000`, use `http://10.0.2.2:3000` and `ws://10.0.2.2:3000/ws`.)*

3. **Add Firebase config**  
   Place your own `google-services.json` inside `app/` *(this file is git-ignored)*.

4. **Build & Run**  
   Open the project in **Android Studio** and hit **Run**, or use Gradle from the terminal:
   ```bash
   ./gradlew assembleDebug
   ./gradlew test
   ```

### High-Level Structure

```text
app/src/main/java/com/sifat/pingpong/
├── config/          # Build-time API & WebSocket URLs
├── data/            # Networking, SQLite storage, E2EE crypto, WebRTC, history transfer
├── firebase/        # FCM push service & event handlers
├── notifications/   # Message, group, and incoming call notifications
└── ui/              # Jetpack Compose screens (auth, chats, groups, calls, profile, QR link)
```

For backend endpoints, WebSocket events, and server setup, see the **[PingPong Backend README](https://github.com/sifat5532/PingPong)**.

---

## Roadmap

- [ ] Group voice & video calls
- [ ] Disappearing messages
- [ ] In-chat message search
- [ ] Even smoother media viewer & gallery
- [ ] Desktop / Web companion client

---

## Contributing

Ideas, bug reports, and pull requests are always welcome!

1. Fork this repository
2. Create a branch: `git checkout -b feat/your-idea`
3. Make your changes and test on an emulator or device
4. Open a Pull Request explaining what you improved

*(Please never commit `env.properties`, `local.properties`, or `app/google-services.json`.)*

---

## License

No `LICENSE` file is currently included in this repository. All rights are reserved by the authors until a license is formally added.

---

## Contributors

Built with care by:

| Contributor | Role |
| :--- | :--- |
| **Sifat Al Islam** | Author & Core Developer · [@sifat5532](https://github.com/sifat5532) |
| **Zarrin Tasnim Ishra** | Author & Core Developer · [@ZTIshra19](https://github.com/ZTIshra19) |

---

<div align="center">

Enjoy private, real-time conversations with **PingPong**. 🏓

**[Backend Repo](https://github.com/sifat5532/PingPong)** · **[Live Server](https://pingpong-a3df.onrender.com/)** · **[Report an Issue](https://github.com/sifat5532/PingPong-Frontend/issues)**

</div>
