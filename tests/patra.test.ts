import fs from 'fs';
import os from 'os';
import path from 'path';
import { newDb } from 'pg-mem';
import { io as ioClient, Socket } from 'socket.io-client';
import request from 'supertest';
import { afterAll, beforeAll, describe, expect, it } from 'vitest';
import { createPatraApp, PatraApp } from '../src/app';
import { loadConfig } from '../src/config';
import { DbClient, runMigrations } from '../src/db/pool';
import { FcmPayload, FcmSender } from '../src/services/fcm';

function connectSocket(baseUrl: string, token: string): Promise<Socket> {
  return new Promise((resolve, reject) => {
    const client = ioClient(baseUrl, {
      auth: { token },
      transports: ['websocket'],
      forceNew: true,
    });
    client.once('connect', () => resolve(client));
    client.once('connect_error', (err) => reject(err));
  });
}

function waitForEvent<T = unknown>(socket: Socket, event: string): Promise<T> {
  return new Promise((resolve, reject) => {
    const timer = setTimeout(() => {
      reject(new Error(`Timed out waiting for socket event "${event}"`));
    }, 5000);

    socket.once(event, (payload: T) => {
      clearTimeout(timer);
      resolve(payload);
    });
  });
}

describe('Patra Server end-to-end', () => {
  let patra: PatraApp;
  let db: DbClient;
  let baseUrl: string;
  let tempUploadDir: string;

  let aliceToken = '';
  let aliceId = '';
  let bobToken = '';
  let bobId = '';
  let conversationId = '';
  const sentPushes: Array<{ token: string; payload: FcmPayload }> = [];

  const mockFcm: FcmSender = {
    isEnabled: () => true,
    sendToToken: async (token, payload) => {
      sentPushes.push({ token, payload });
      return true;
    },
  };

  beforeAll(async () => {
    const mem = newDb({ autoCreateForeignKeyIndices: true });
    const { Pool } = mem.adapters.createPg();
    db = new Pool() as unknown as DbClient;

    await runMigrations(db);

    tempUploadDir = fs.mkdtempSync(path.join(os.tmpdir(), 'patra-uploads-'));
    const config = loadConfig({
      port: 0,
      nodeEnv: 'test',
      jwtSecret: 'test-secret-at-least-32-characters-long',
      uploadDir: tempUploadDir,
    });

    patra = createPatraApp(db, config, mockFcm);
    await new Promise<void>((resolve) => {
      patra.httpServer.listen(0, '127.0.0.1', () => resolve());
    });

    const address = patra.httpServer.address();
    if (!address || typeof address === 'string') {
      throw new Error('Failed to resolve test server address');
    }
    baseUrl = `http://127.0.0.1:${address.port}`;
  });

  afterAll(async () => {
    patra.io.close();
    await new Promise<void>((resolve) => patra.httpServer.close(() => resolve()));
    fs.rmSync(tempUploadDir, { recursive: true, force: true });
  });

  it('returns healthy status', async () => {
    const res = await request(patra.app).get('/health');
    expect(res.status).toBe(200);
    expect(res.body).toEqual({ ok: true, service: 'patra-server' });
  });

  it('registers, logs in, updates profile, searches users, and syncs contacts', async () => {
    const regAlice = await request(patra.app).post('/api/auth/register').send({
      phone: '9876543210',
      username: 'Alice_01',
      displayName: 'Alice',
      password: 'password123',
    });
    expect(regAlice.status).toBe(201);
    expect(regAlice.body.user.phone).toBe('+919876543210');
    expect(regAlice.body.user.username).toBe('alice_01');
    aliceToken = regAlice.body.token;
    aliceId = regAlice.body.user.id;

    const dupAlice = await request(patra.app).post('/api/auth/register').send({
      phone: '+919876543210',
      username: 'alice_other',
      displayName: 'Alice Dup',
      password: 'password123',
    });
    expect(dupAlice.status).toBe(409);

    const regBob = await request(patra.app).post('/api/auth/register').send({
      phone: '+919123456789',
      username: 'bob',
      displayName: 'Bob',
      password: 'password123',
    });
    expect(regBob.status).toBe(201);
    bobToken = regBob.body.token;
    bobId = regBob.body.user.id;

    const loginRes = await request(patra.app).post('/api/auth/login').send({
      identifier: 'bob',
      password: 'password123',
    });
    expect(loginRes.status).toBe(200);
    expect(loginRes.body.user.id).toBe(bobId);

    const patchRes = await request(patra.app)
      .patch('/api/auth/me')
      .set('Authorization', `Bearer ${aliceToken}`)
      .send({ about: 'Building Patra!' });
    expect(patchRes.status).toBe(200);
    expect(patchRes.body.user.about).toBe('Building Patra!');

    const bobFcmRes = await request(patra.app)
      .patch('/api/auth/me')
      .set('Authorization', `Bearer ${bobToken}`)
      .send({ fcmToken: 'bob-fcm-device-token' });
    expect(bobFcmRes.status).toBe(200);

    const iceRes = await request(patra.app)
      .get('/api/calls/ice-servers')
      .set('Authorization', `Bearer ${aliceToken}`);
    expect(iceRes.status).toBe(200);
    expect(iceRes.body.iceServers.length).toBeGreaterThan(0);

    const searchPartialRes = await request(patra.app)
      .get('/api/users?search=bo')
      .set('Authorization', `Bearer ${aliceToken}`);
    expect(searchPartialRes.status).toBe(200);
    expect(searchPartialRes.body.users).toHaveLength(0);

    const searchRes = await request(patra.app)
      .get('/api/users?search=@bob')
      .set('Authorization', `Bearer ${aliceToken}`);
    expect(searchRes.status).toBe(200);
    expect(searchRes.body.users).toHaveLength(1);
    expect(searchRes.body.users[0].id).toBe(bobId);

    const searchPhoneRes = await request(patra.app)
      .get('/api/users?search=9123456789')
      .set('Authorization', `Bearer ${aliceToken}`);
    expect(searchPhoneRes.status).toBe(200);
    expect(searchPhoneRes.body.users).toHaveLength(1);
    expect(searchPhoneRes.body.users[0].id).toBe(bobId);

    const listUsersRes = await request(patra.app)
      .get('/api/users')
      .set('Authorization', `Bearer ${aliceToken}`);
    expect(listUsersRes.status).toBe(200);
    expect(listUsersRes.body.users).toHaveLength(0);

    const syncRes = await request(patra.app)
      .post('/api/users/sync-contacts')
      .set('Authorization', `Bearer ${aliceToken}`)
      .send({ phones: ['100', '*123#', '+91 91234-56789', '0000000000'] });
    expect(syncRes.status).toBe(200);
    expect(syncRes.body.contacts).toHaveLength(1);
    expect(syncRes.body.contacts[0].id).toBe(bobId);
  });

  it('uploads and serves media files', async () => {
    const uploadRes = await request(patra.app)
      .post('/api/media/upload')
      .set('Authorization', `Bearer ${aliceToken}`)
      .attach('file', Buffer.from('hello-patra-image'), {
        filename: 'photo.png',
        contentType: 'image/png',
      });

    expect(uploadRes.status).toBe(201);
    expect(uploadRes.body.mediaUrl).toMatch(/^\/uploads\/.+\.png$/);
    expect(uploadRes.body.mimeType).toBe('image/png');

    const downloadRes = await request(patra.app).get(uploadRes.body.mediaUrl);
    expect(downloadRes.status).toBe(200);
    expect(Buffer.from(downloadRes.body).toString()).toBe('hello-patra-image');
  });

  it('handles offline->delivered->read receipts, typing, chat list, and call signaling', async () => {
    const aliceSocket = await connectSocket(baseUrl, aliceToken);

    // 1. Send message while Bob is offline -> status should be 'sent'
    const firstAck = await new Promise<{
      ok: boolean;
      message: { id: string; conversationId: string; status: string };
    }>((resolve) => {
      aliceSocket.emit(
        'message:send',
        {
          recipientId: bobId,
          clientMsgId: 'client-msg-1',
          type: 'text',
          body: 'Namaste Bob!',
        },
        resolve
      );
    });

    expect(firstAck.ok).toBe(true);
    expect(firstAck.message.status).toBe('sent');
    conversationId = firstAck.message.conversationId;

    // 2. When Bob connects, pending message automatically transitions to 'delivered'
    const deliveredStatusPromise = waitForEvent<{
      conversationId: string;
      messageIds: string[];
      status: string;
    }>(aliceSocket, 'message:status');

    const bobSocket = await connectSocket(baseUrl, bobToken);
    const deliveredEvent = await deliveredStatusPromise;
    expect(deliveredEvent.status).toBe('delivered');
    expect(deliveredEvent.messageIds).toContain(firstAck.message.id);

    // 3. Typing indicator
    const typingPromise = waitForEvent<{
      conversationId: string;
      userId: string;
      isTyping: boolean;
    }>(bobSocket, 'typing:update');

    aliceSocket.emit('typing:start', { conversationId, recipientId: bobId });
    const typingEvent = await typingPromise;
    expect(typingEvent).toEqual({
      conversationId,
      userId: aliceId,
      isTyping: true,
    });

    // 4. Online message delivery with replyTo
    const bobNewMsgPromise = waitForEvent<{
      id: string;
      body: string;
      status: string;
      replyTo: { id: string; body: string; senderName: string } | null;
    }>(bobSocket, 'message:new');
    const secondAck = await new Promise<{
      ok: boolean;
      message: { id: string; status: string; replyTo: { id: string; body: string } | null };
    }>((resolve) => {
      aliceSocket.emit(
        'message:send',
        {
          recipientId: bobId,
          conversationId,
          clientMsgId: 'client-msg-2',
          type: 'text',
          body: 'Kaise ho?',
          replyToId: firstAck.message.id,
        },
        resolve
      );
    });
    expect(secondAck.ok).toBe(true);
    expect(secondAck.message.status).toBe('delivered');
    expect(secondAck.message.replyTo?.id).toBe(firstAck.message.id);
    expect(secondAck.message.replyTo?.body).toBe('Namaste Bob!');

    const bobReceived = await bobNewMsgPromise;
    expect(bobReceived.body).toBe('Kaise ho?');
    expect(bobReceived.replyTo?.id).toBe(firstAck.message.id);

    // 4b. REST fallback POST /api/chats/:chatId/messages with replyTo
    const restSendRes = await request(patra.app)
      .post(`/api/chats/${conversationId}/messages`)
      .set('Authorization', `Bearer ${bobToken}`)
      .send({
        clientMsgId: 'client-msg-3',
        type: 'text',
        body: 'Mast hoon!',
        replyToId: bobReceived.id,
      });
    expect(restSendRes.status).toBe(201);
    expect(restSendRes.body.message.replyTo?.body).toBe('Kaise ho?');

    // 5. Read receipt
    const readStatusPromise = waitForEvent<{
      conversationId: string;
      messageIds: string[];
      status: string;
    }>(aliceSocket, 'message:status');

    await new Promise((resolve) => {
      bobSocket.emit('message:read', { conversationId }, resolve);
    });
    const readEvent = await readStatusPromise;
    expect(readEvent.status).toBe('read');
    expect(readEvent.messageIds.length).toBeGreaterThanOrEqual(2);

    // 6. Chat list & message history REST endpoints
    const chatsRes = await request(patra.app)
      .get('/api/chats')
      .set('Authorization', `Bearer ${bobToken}`);
    expect(chatsRes.status).toBe(200);
    expect(chatsRes.body.chats).toHaveLength(1);
    expect(chatsRes.body.chats[0].unreadCount).toBe(0);
    expect(chatsRes.body.chats[0].lastMessage.body).toBe('Mast hoon!');

    const historyRes = await request(patra.app)
      .get(`/api/chats/${conversationId}/messages`)
      .set('Authorization', `Bearer ${bobToken}`);
    expect(historyRes.status).toBe(200);
    expect(historyRes.body.messages.map((m: { body: string }) => m.body)).toEqual([
      'Namaste Bob!',
      'Kaise ho?',
      'Mast hoon!',
    ]);
    expect(historyRes.body.messages[1].replyTo?.body).toBe('Namaste Bob!');
    expect(historyRes.body.messages[2].replyTo?.body).toBe('Kaise ho?');

    // 6b. Delete chat for Bob (hides & clears history for Bob, keeps Alice intact)
    const delRes = await request(patra.app)
      .delete(`/api/chats/${conversationId}`)
      .set('Authorization', `Bearer ${bobToken}`);
    expect(delRes.status).toBe(200);
    expect(delRes.body.ok).toBe(true);

    const bobChatsAfterDelete = await request(patra.app)
      .get('/api/chats')
      .set('Authorization', `Bearer ${bobToken}`);
    expect(bobChatsAfterDelete.status).toBe(200);
    expect(bobChatsAfterDelete.body.chats).toHaveLength(0);

    const bobHistoryAfterDelete = await request(patra.app)
      .get(`/api/chats/${conversationId}/messages`)
      .set('Authorization', `Bearer ${bobToken}`);
    expect(bobHistoryAfterDelete.status).toBe(200);
    expect(bobHistoryAfterDelete.body.messages).toHaveLength(0);

    const aliceChatsAfterBobDelete = await request(patra.app)
      .get('/api/chats')
      .set('Authorization', `Bearer ${aliceToken}`);
    expect(aliceChatsAfterBobDelete.status).toBe(200);
    expect(aliceChatsAfterBobDelete.body.chats).toHaveLength(1);

    // 7. Voice/Video Call Signaling
    const incomingCallPromise = waitForEvent<{
      callId: string;
      callerId: string;
      callType: string;
    }>(bobSocket, 'call:incoming');

    const inviteAck = await new Promise<{ ok: boolean; recipientOnline: boolean }>(
      (resolve) => {
        aliceSocket.emit(
          'call:invite',
          {
            callId: 'call-123',
            recipientId: bobId,
            callType: 'video',
            roomId: 'room-123',
          },
          resolve
        );
      }
    );
    expect(inviteAck).toEqual({ ok: true, recipientOnline: true });

    const incomingCall = await incomingCallPromise;
    expect(incomingCall.callId).toBe('call-123');
    expect(incomingCall.callerId).toBe(aliceId);
    expect(incomingCall.callType).toBe('video');

    const callAcceptedPromise = waitForEvent<{ callId: string; responderId: string }>(
      aliceSocket,
      'call:accepted'
    );
    bobSocket.emit('call:accept', {
      callId: 'call-123',
      callerId: aliceId,
      roomId: 'room-123',
    });
    const accepted = await callAcceptedPromise;
    expect(accepted.responderId).toBe(bobId);

    const iceForwardPromise = waitForEvent<{ callId: string; candidate: { sdpMid: string } }>(
      bobSocket,
      'call:ice-candidate'
    );
    aliceSocket.emit('call:ice-candidate', {
      callId: 'call-123',
      peerId: bobId,
      candidate: { sdpMid: '0', sdpMLineIndex: 0, sdp: 'candidate:1' },
    });
    const forwardedIce = await iceForwardPromise;
    expect(forwardedIce.candidate.sdpMid).toBe('0');

    const callEndedPromise = waitForEvent<{ callId: string; endedBy: string }>(
      bobSocket,
      'call:ended'
    );
    aliceSocket.emit('call:end', { callId: 'call-123', peerId: bobId });
    const ended = await callEndedPromise;
    expect(ended.endedBy).toBe(aliceId);

    // Offline message + call invite should both trigger FCM pushes for Bob
    expect(sentPushes.some((p) => p.token === 'bob-fcm-device-token' && p.payload.data?.type === 'chat')).toBe(true);
    expect(sentPushes.some((p) => p.token === 'bob-fcm-device-token' && p.payload.data?.type === 'call')).toBe(true);

    aliceSocket.disconnect();
    bobSocket.disconnect();
  });
});
