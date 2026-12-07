# Patra Server

Custom Node.js + TypeScript + Socket.io + PostgreSQL backend for the **Patra** Android chat application.

## Features
- **Auth & Profile:** Register, Login (phone or username), JWT auth, profile update, FCM token storage (`POST /api/auth/register`, `POST /api/auth/login`, `GET /api/auth/me`, `PATCH /api/auth/me`).
- **User Discovery:** Search by username/name/phone (`GET /api/users?search=...`) and phone contact sync (`POST /api/users/sync-contacts`).
- **1-on-1 Chats:** Conversation list with unread counts and last message (`GET /api/chats`), get-or-create chat (`POST /api/chats`), paginated history (`GET /api/chats/:chatId/messages`).
- **Real-Time Socket.io:**
  - `message:send`, `message:new` (idempotent via `clientMsgId`)
  - Delivery & Read ticks (`message:delivered`, `message:read`, `message:status`)
  - Online / Last Seen (`presence:update`) and Typing indicators (`typing:start`, `typing:stop`, `typing:update`)
  - Voice/Video call signaling (`call:invite`, `call:incoming`, `call:accept`, `call:accepted`, `call:reject`, `call:rejected`, `call:end`, `call:ended`, `call:ice-candidate`)
- **Media Upload:** Multipart file upload (`POST /api/media/upload`) served at `/uploads/<filename>`.

## Local Development
1. Copy `.env.example` to `.env` and configure `DATABASE_URL` and `JWT_SECRET`.
2. Or run PostgreSQL + Patra Server via Docker Compose:
   ```bash
   docker compose up --build -d
   ```
3. Or run in dev mode against a local/Neon PostgreSQL database:
   ```bash
   npm install
   npm run dev
   ```
4. Run automated tests:
   ```bash
   npm test
   ```

## Free Deployment (Neon PostgreSQL + Render)
1. Create a free PostgreSQL database on **Neon** and copy its connection string.
2. Push this repo to GitHub and create a **Web Service** on **Render** (uses `render.yaml` automatically).
3. Set `DATABASE_URL` to your Neon connection string (`DATABASE_SSL=true`).
4. Point your Android app to `https://<your-render-app>.onrender.com`.
