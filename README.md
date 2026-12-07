<p align="center">
  <img src="docs/patra-logo.svg" alt="Patra Logo" width="96" height="96" />
</p>

# Patra — Real-Time Messaging, Calling & Android Chat App

**Patra** is a full-stack, WhatsApp-style real-time messaging and WebRTC audio/video calling platform consisting of:
1. **Patra Server** (`src/`) — Custom Node.js + TypeScript + Express + Socket.io + PostgreSQL backend hosted on Render & Neon.
2. **Patra Android App** (`android/`) — Native Kotlin + Jetpack Compose Android client with offline caching, contact sync, image sharing, FCM push notifications, and WebRTC P2P calling.

---

## Architecture Overview

```text
+----------------------------------+         HTTPS REST + WSS Socket.io         +----------------------------------+
|   Patra Android App (Kotlin)     | <========================================> |  Patra Server (Node.js / Render) |
| - Jetpack Compose + Material 3   |                                            | - Express REST APIs + Multer     |
| - Socket.io Client + OkHttp      |         WebRTC P2P Audio / Video           | - Socket.io Chat & Call Signal   |
| - WebRTC SDK (Audio / Video)     | <----------------------------------------> | - Neon PostgreSQL (pg + SSL)     |
| - Firebase Cloud Messaging (FCM) |   (STUN/TURN ICE via /api/calls/ice-servers)| - FCM HTTP v1 Push Notifications |
+----------------------------------+                                            +----------------------------------+
```

---

## Tech Stack Used

### Backend (`patra-server`)
| Component | Technology / Library | Purpose |
| :--- | :--- | :--- |
| **Runtime & Language** | Node.js, TypeScript (`tsc`, `tsx`) | Type-safe backend server |
| **HTTP & Security** | Express, Helmet, CORS, Zod | REST APIs, security headers, request validation |
| **Real-Time Engine** | Socket.io (`socket.io`) | Instant messaging, typing, online presence, call signaling |
| **Database** | PostgreSQL (`pg`, Neon Serverless Postgres) | Persistent `users`, `conversations`, `messages` storage |
| **Auth & Crypto** | JWT (`jsonwebtoken`), Node `crypto.scryptSync` | Password hashing & stateless token authentication |
| **Media Upload** | Multer (`multer`) | Multipart image/file upload & `/uploads` static serving |
| **Push Notifications** | Firebase HTTP v1 (`crypto` RS256 JWT + `fetch`) | Offline message & high-priority incoming call pushes |
| **Testing** | Vitest, Supertest, `pg-mem`, `socket.io-client` | Automated end-to-end REST & WebSocket integration tests |
| **Deployment** | Docker, Docker Compose, Render (`render.yaml`), Neon CLI (`neon.ts`) | Containerized local runs & free-tier cloud deployment |

### Android App (`android/`)
| Component | Technology / Library | Purpose |
| :--- | :--- | :--- |
| **UI & Navigation** | Kotlin, Jetpack Compose, Material 3, Navigation 3 | Modern declarative UI, custom Patra adaptive logo & dark/light theme |
| **Networking & JSON** | OkHttp 4, `kotlinx-serialization-json` | REST calls, multipart image upload, Render cold-start friendly timeouts |
| **Real-Time Messaging** | `io.socket:socket.io-client` | Real-time chat, delivery/read ticks, typing, presence, WebRTC signaling |
| **Voice & Video Calls** | `io.github.webrtc-sdk:android` | Free P2P audio/video calling with camera flip, mute, speakerphone, STUN/TURN |
| **Push Notifications** | Firebase Messaging (`firebase-bom`), `NotificationCompat` | Background chat & incoming call notifications (Android 13+ permission support) |
| **Images & Offline Cache** | Coil (`coil-compose`), `SharedPreferences` | Image loading in chat bubbles & local offline cache for chats/messages |

---

## What Was Built (Features & Fixes)

### 1. Authentication, Profile & Security
- Phone number normalization (`+91` default for 10-digit numbers) so login, registration, and phone contact sync match consistently.
- Register (`POST /api/auth/register`) and Login (`POST /api/auth/login` via phone or username) with clear field-level validation errors and password visibility toggle.
- Profile management (`GET /api/auth/me`, `PATCH /api/auth/me`) for display name, about bio, avatar URL, and device FCM token registration.
- Clean UI without exposed server configuration fields (`BuildConfig.PATRA_BASE_URL` configures the backend endpoint at build time).

### 2. User Discovery & Contact Sync
- **Registered Users List & Search** (`GET /api/users?search=...`): Strips leading `@` so `@username`, display name, and phone searches all match smoothly.
- **Phone Contact Sync** (`POST /api/users/sync-contacts`): Reads device phone contacts (`READ_CONTACTS` runtime permission), filters valid 7–15 digit numbers (ignoring helpline/short codes like `100` or `*123#`), and returns registered Patra contacts.

### 3. Real-Time 1-on-1 Chat & Media
- Idempotent message delivery using `clientMsgId` to prevent duplicates on flaky mobile networks.
- WhatsApp-style message status ticks:
  - `✓` **Sent** (saved in Neon DB while recipient is offline)
  - `✓✓` **Delivered** (auto-marked on recipient connect or immediate online receipt)
  - `✓✓` **Read** (blue ticks when chat screen is opened)
- Live **Online / Last Seen** and **Typing...** indicators.
- Photo picker (`PickVisualMedia`) with multipart upload to `/api/media/upload` and inline Coil rendering.
- Fixed edge-to-edge chat keyboard behavior (`windowSoftInputMode="adjustResize"` on `MainActivity` + `WindowInsets.navigationBars.union(WindowInsets.ime)` on the composer bar) so the `TopAppBar` stays constant when the keyboard opens.

### 4. Free WebRTC Audio & Video Calls
- Uses `io.github.webrtc-sdk:android` + Patra Server Socket.io signaling (`call:invite`, `call:accept`, `call:reject`, `call:end`, `call:ice-candidate`).
- `GET /api/calls/ice-servers` serves free Google STUN servers by default (`stun:stun.l.google.com:19302`) and supports optional custom TURN servers via `ICE_SERVERS_JSON`.
- Full-screen `ActiveCallScreen` with remote/local video surfaces, mute mic, speaker toggle, front/back camera flip, and runtime `RECORD_AUDIO` / `CAMERA` permission prompts.

### 5. Firebase Cloud Messaging (FCM) Push Notifications
- Lightweight server-side FCM HTTP v1 sender (`src/services/fcm.ts`) triggers notifications when recipients are offline for messages or incoming calls (`highPriority: true`).
- Android `PatraFirebaseMessagingService` & `NotificationHelper` create `patra_messages` and `patra_calls` channels and display notifications cleanly.
- Conditional `google-services` plugin in `android/app/build.gradle.kts` allows compiling even before `google-services.json` is added.

### 6. Custom Patra Branding
- Custom adaptive launcher icon (`ic_launcher_background.xml`, `ic_launcher_foreground.xml`) and in-app Auth logo (`ic_patra_logo.xml`) with an emerald-teal gradient and paper-letter chat emblem.

---

## Secrets & Environment Setup (Kept Out of Git)

All sensitive keys, database credentials, and Firebase config files are **excluded from Git** via `.gitignore`:
- `.env` / `.env.local` (Neon database URL, JWT secret, Firebase Service Account JSON)
- `.neon/` (local Neon CLI project link)
- `android/app/google-services.json` (Android Firebase config)
- `*-firebase-adminsdk-*.json`, `*.jks`, `*.keystore`, `*.pem`, `*.key`

### Backend Environment Variables (`.env.example`)
Copy `.env.example` to `.env` (or `.env.local` via `neon init`):

| Variable | Required | Description |
| :--- | :--- | :--- |
| `PORT` | No | Server port (default `3000`) |
| `NODE_ENV` | No | `development` or `production` |
| `DATABASE_URL` | Yes | PostgreSQL / Neon connection string |
| `DATABASE_SSL` | No | Set `true` for Neon / SSL Postgres (auto-enabled for `.neon.tech` / `sslmode=require`) |
| `JWT_SECRET` | Yes | Random secret (minimum 16 characters; 32+ recommended) |
| `JWT_EXPIRES_IN` | No | JWT expiry (default `30d`) |
| `UPLOAD_DIR` | No | Local folder for uploaded media (default `./uploads`) |
| `MAX_FILE_SIZE_MB` | No | Max upload size in MB (default `20`) |
| `CORS_ORIGIN` | No | Allowed origins (default `*`) |
| `FIREBASE_SERVICE_ACCOUNT_JSON` | Optional | Firebase Admin SDK private key JSON for sending FCM pushes |
| `ICE_SERVERS_JSON` | Optional | Custom STUN/TURN ICE server JSON array for WebRTC relays |

### Android Firebase Setup
Copy `android/app/google-services.example.json` to `android/app/google-services.json` and replace the placeholders with your Firebase Android app (`com.patra.chat`) config from Firebase Console.

---

## Running Locally & Testing

### 1. Backend Server
```bash
npm install
npm run build
npm test          # Runs Vitest integration tests (REST + Socket.io + mock FCM on pg-mem)
npm run dev       # Starts server in watch mode (auto-creates Postgres tables on boot)
```
Or run with Docker Compose (local Postgres + Patra Server):
```bash
docker compose up --build -d
```

### 2. Android App
```bash
cd android
./gradlew testDebugUnitTest
./gradlew assembleDebug
```
The debug APK is generated at `android/app/build/outputs/apk/debug/app-debug.apk`.

---

## Cloud Deployment (Neon + Render)
1. **Database:** Provision a free PostgreSQL database on [Neon](https://console.neon.tech/) (or link via `neon init`). Tables (`users`, `conversations`, `messages`) are created automatically by `runMigrations` on server startup.
2. **Backend:** Deploy on [Render](https://dashboard.render.com/) using `render.yaml` (`npm ci && npm run build` -> `npm start`, health check at `/health`) and configure `DATABASE_URL`, `DATABASE_SSL=true`, `JWT_SECRET`, and optionally `FIREBASE_SERVICE_ACCOUNT_JSON` and `ICE_SERVERS_JSON` in Render's **Environment** tab.

---

## License
This project is licensed under the [MIT License](LICENSE) — anyone is free to use, modify, and distribute it.
