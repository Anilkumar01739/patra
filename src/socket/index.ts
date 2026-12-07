import crypto from 'crypto';
import { Server as HttpServer } from 'http';
import { Server as SocketIOServer, Socket } from 'socket.io';
import { z } from 'zod';
import { AppConfig } from '../config';
import { DbClient } from '../db/pool';
import { getOrCreateConversation } from '../routes/chats';
import { FcmSender } from '../services/fcm';
import { PresenceService } from '../services/presence';
import { ConversationRow, MessageRow, toPublicMessage } from '../types';
import { verifyAccessToken } from '../utils/auth';

const sendMessageSchema = z
  .object({
    recipientId: z.string().uuid(),
    clientMsgId: z.string().max(120).optional(),
    type: z.enum(['text', 'image', 'video', 'audio', 'file']).default('text'),
    body: z.string().max(4000).nullable().optional(),
    mediaUrl: z.string().max(500).nullable().optional(),
    mediaMime: z.string().max(120).nullable().optional(),
    mediaSize: z.number().int().nonnegative().nullable().optional(),
  })
  .refine(
    (data) =>
      (typeof data.body === 'string' && data.body.trim().length > 0) ||
      (typeof data.mediaUrl === 'string' && data.mediaUrl.trim().length > 0),
    { message: 'Either body or mediaUrl is required' }
  );

const typingSchema = z.object({
  conversationId: z.string().uuid(),
  recipientId: z.string().uuid(),
});

const deliveredSchema = z.object({
  messageId: z.string().uuid(),
});

const readSchema = z.object({
  conversationId: z.string().uuid(),
});

const callInviteSchema = z.object({
  callId: z.string().min(1).max(120),
  recipientId: z.string().uuid(),
  callType: z.enum(['audio', 'video']),
  roomId: z.string().max(120).optional(),
  offer: z.unknown().optional(),
});

const callAcceptSchema = z.object({
  callId: z.string().min(1).max(120),
  callerId: z.string().uuid(),
  roomId: z.string().max(120).optional(),
  answer: z.unknown().optional(),
});

const callRejectSchema = z.object({
  callId: z.string().min(1).max(120),
  callerId: z.string().uuid(),
  reason: z.string().max(120).optional(),
});

const callEndSchema = z.object({
  callId: z.string().min(1).max(120),
  peerId: z.string().uuid(),
});

const iceCandidateSchema = z.object({
  callId: z.string().min(1).max(120),
  peerId: z.string().uuid(),
  candidate: z.unknown(),
});

type AckFn = (response: Record<string, unknown>) => void;

function userRoom(userId: string): string {
  return `user:${userId}`;
}

function replyAck(ack: unknown, payload: Record<string, unknown>): void {
  if (typeof ack === 'function') {
    (ack as AckFn)(payload);
  }
}

async function getUserPushTarget(
  db: DbClient,
  targetUserId: string,
  senderId: string
): Promise<{ fcmToken: string | null; senderName: string }> {
  const [targetRes, senderRes] = await Promise.all([
    db.query<{ fcm_token: string | null }>(
      'SELECT fcm_token FROM users WHERE id = $1 LIMIT 1',
      [targetUserId]
    ),
    db.query<{ display_name: string; username: string }>(
      'SELECT display_name, username FROM users WHERE id = $1 LIMIT 1',
      [senderId]
    ),
  ]);

  const sender = senderRes.rows[0];
  return {
    fcmToken: targetRes.rows[0]?.fcm_token ?? null,
    senderName: sender?.display_name ?? sender?.username ?? 'Patra User',
  };
}

export function attachSocketServer(
  httpServer: HttpServer,
  db: DbClient,
  config: AppConfig,
  presence: PresenceService,
  fcm?: FcmSender
): SocketIOServer {
  const io = new SocketIOServer(httpServer, {
    cors: {
      origin: config.corsOrigin === '*' ? '*' : config.corsOrigin.split(','),
      methods: ['GET', 'POST'],
    },
  });

  io.use((socket, next) => {
    const rawAuth =
      (typeof socket.handshake.auth?.token === 'string'
        ? socket.handshake.auth.token
        : undefined) ??
      (typeof socket.handshake.headers.authorization === 'string' &&
      socket.handshake.headers.authorization.startsWith('Bearer ')
        ? socket.handshake.headers.authorization.slice(7)
        : undefined);

    if (!rawAuth) {
      next(new Error('Unauthorized: missing token'));
      return;
    }

    try {
      const payload = verifyAccessToken(rawAuth.trim(), config.jwtSecret);
      socket.data.userId = payload.sub;
      socket.data.username = payload.username;
      next();
    } catch {
      next(new Error('Unauthorized: invalid token'));
    }
  });

  io.on('connection', async (socket: Socket) => {
    const userId = socket.data.userId as string;
    const username = socket.data.username as string;

    await socket.join(userRoom(userId));
    const becameOnline = presence.addSocket(userId, socket.id);

    if (becameOnline) {
      const now = new Date().toISOString();
      socket.broadcast.emit('presence:update', {
        userId,
        isOnline: true,
        lastSeenAt: now,
      });
    }

    // Auto-mark any pending 'sent' messages to this user as 'delivered'
    try {
      const pending = await db.query<MessageRow>(
        `SELECT m.* FROM messages m
         INNER JOIN conversations c ON c.id = m.conversation_id
         WHERE (c.user_a_id = $1 OR c.user_b_id = $1)
           AND m.sender_id <> $1
           AND m.status = 'sent'`,
        [userId]
      );

      if (pending.rows.length > 0) {
        const deliveredAt = new Date();
        const ids = pending.rows.map((m) => m.id);
        const placeholders = ids.map((_, i) => `$${i + 2}`).join(', ');
        await db.query(
          `UPDATE messages SET status = 'delivered', delivered_at = $1
           WHERE id IN (${placeholders})`,
          [deliveredAt, ...ids]
        );

        for (const msg of pending.rows) {
          io.to(userRoom(msg.sender_id)).emit('message:status', {
            conversationId: msg.conversation_id,
            messageIds: [msg.id],
            status: 'delivered',
            deliveredAt: deliveredAt.toISOString(),
          });
        }
      }
    } catch {
      // Non-fatal startup sync error
    }

    socket.on('message:send', async (rawPayload: unknown, ack: unknown) => {
      const parsed = sendMessageSchema.safeParse(rawPayload);
      if (!parsed.success) {
        replyAck(ack, { ok: false, error: 'Invalid message payload' });
        return;
      }

      const data = parsed.data;
      if (data.recipientId === userId) {
        replyAck(ack, { ok: false, error: 'Cannot message yourself' });
        return;
      }

      try {
        const recipientRes = await db.query<{ id: string }>(
          'SELECT id FROM users WHERE id = $1 LIMIT 1',
          [data.recipientId]
        );
        if (recipientRes.rows.length === 0) {
          replyAck(ack, { ok: false, error: 'Recipient not found' });
          return;
        }

        if (data.clientMsgId) {
          const dup = await db.query<MessageRow>(
            'SELECT * FROM messages WHERE sender_id = $1 AND client_msg_id = $2 LIMIT 1',
            [userId, data.clientMsgId]
          );
          if (dup.rows[0]) {
            replyAck(ack, { ok: true, message: toPublicMessage(dup.rows[0]) });
            return;
          }
        }

        const conv = await getOrCreateConversation(db, userId, data.recipientId);
        const recipientOnline = presence.isOnline(data.recipientId);
        const now = new Date();
        const status = recipientOnline ? 'delivered' : 'sent';
        const deliveredAt = recipientOnline ? now : null;

        const inserted = await db.query<MessageRow>(
          `INSERT INTO messages (
             id, conversation_id, sender_id, client_msg_id, type,
             body, media_url, media_mime, media_size, status, delivered_at, created_at
           )
           VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9, $10, $11, $12)
           RETURNING *`,
          [
            crypto.randomUUID(),
            conv.id,
            userId,
            data.clientMsgId ?? null,
            data.type,
            data.body?.trim() ?? null,
            data.mediaUrl ?? null,
            data.mediaMime ?? null,
            data.mediaSize ?? null,
            status,
            deliveredAt,
            now,
          ]
        );

        await db.query('UPDATE conversations SET updated_at = $1 WHERE id = $2', [
          now,
          conv.id,
        ]);

        const publicMsg = toPublicMessage(inserted.rows[0]);
        io.to(userRoom(data.recipientId)).emit('message:new', publicMsg);
        socket.to(userRoom(userId)).emit('message:new', publicMsg);

        if (!recipientOnline && fcm?.isEnabled()) {
          void getUserPushTarget(db, data.recipientId, userId).then(
            ({ fcmToken, senderName }) => {
              if (!fcmToken) return;
              return fcm.sendToToken(fcmToken, {
                title: senderName,
                body:
                  data.body?.trim() ||
                  (data.type === 'image' ? 'Sent a photo' : 'Sent an attachment'),
                data: {
                  type: 'chat',
                  conversationId: conv.id,
                  senderId: userId,
                  senderName,
                },
              });
            }
          );
        }

        replyAck(ack, { ok: true, message: publicMsg });
      } catch (err) {
        replyAck(ack, {
          ok: false,
          error: err instanceof Error ? err.message : 'Failed to send message',
        });
      }
    });

    socket.on('message:delivered', async (rawPayload: unknown, ack: unknown) => {
      const parsed = deliveredSchema.safeParse(rawPayload);
      if (!parsed.success) {
        replyAck(ack, { ok: false, error: 'Invalid payload' });
        return;
      }

      const msgRes = await db.query<MessageRow>(
        'SELECT * FROM messages WHERE id = $1 LIMIT 1',
        [parsed.data.messageId]
      );
      const msg = msgRes.rows[0];
      if (!msg || msg.sender_id === userId) {
        replyAck(ack, { ok: false, error: 'Message not found' });
        return;
      }

      const convRes = await db.query<ConversationRow>(
        'SELECT * FROM conversations WHERE id = $1 LIMIT 1',
        [msg.conversation_id]
      );
      const conv = convRes.rows[0];
      if (!conv || (conv.user_a_id !== userId && conv.user_b_id !== userId)) {
        replyAck(ack, { ok: false, error: 'Forbidden' });
        return;
      }

      if (msg.status === 'sent') {
        const deliveredAt = new Date();
        await db.query(
          `UPDATE messages SET status = 'delivered', delivered_at = $1 WHERE id = $2`,
          [deliveredAt, msg.id]
        );
        io.to(userRoom(msg.sender_id)).emit('message:status', {
          conversationId: msg.conversation_id,
          messageIds: [msg.id],
          status: 'delivered',
          deliveredAt: deliveredAt.toISOString(),
        });
      }

      replyAck(ack, { ok: true });
    });

    socket.on('message:read', async (rawPayload: unknown, ack: unknown) => {
      const parsed = readSchema.safeParse(rawPayload);
      if (!parsed.success) {
        replyAck(ack, { ok: false, error: 'Invalid payload' });
        return;
      }

      const { conversationId } = parsed.data;
      const convRes = await db.query<ConversationRow>(
        'SELECT * FROM conversations WHERE id = $1 LIMIT 1',
        [conversationId]
      );
      const conv = convRes.rows[0];
      if (!conv || (conv.user_a_id !== userId && conv.user_b_id !== userId)) {
        replyAck(ack, { ok: false, error: 'Forbidden' });
        return;
      }

      const unreadRes = await db.query<{ id: string; sender_id: string }>(
        `SELECT id, sender_id FROM messages
         WHERE conversation_id = $1 AND sender_id <> $2 AND status <> 'read'`,
        [conversationId, userId]
      );

      if (unreadRes.rows.length > 0) {
        const readAt = new Date();
        const ids = unreadRes.rows.map((r) => r.id);
        const placeholders = ids.map((_, i) => `$${i + 2}`).join(', ');
        await db.query(
          `UPDATE messages
           SET status = 'read',
               read_at = $1,
               delivered_at = COALESCE(delivered_at, $1)
           WHERE id IN (${placeholders})`,
          [readAt, ...ids]
        );

        const otherUserId =
          conv.user_a_id === userId ? conv.user_b_id : conv.user_a_id;
        io.to(userRoom(otherUserId)).emit('message:status', {
          conversationId,
          messageIds: ids,
          status: 'read',
          readAt: readAt.toISOString(),
        });
      }

      replyAck(ack, { ok: true, count: unreadRes.rows.length });
    });

    socket.on('typing:start', (rawPayload: unknown) => {
      const parsed = typingSchema.safeParse(rawPayload);
      if (!parsed.success) return;
      io.to(userRoom(parsed.data.recipientId)).emit('typing:update', {
        conversationId: parsed.data.conversationId,
        userId,
        isTyping: true,
      });
    });

    socket.on('typing:stop', (rawPayload: unknown) => {
      const parsed = typingSchema.safeParse(rawPayload);
      if (!parsed.success) return;
      io.to(userRoom(parsed.data.recipientId)).emit('typing:update', {
        conversationId: parsed.data.conversationId,
        userId,
        isTyping: false,
      });
    });

    // Voice & Video Call Signaling (supports both WebRTC P2P & room-based SDKs)
    socket.on('call:invite', async (rawPayload: unknown, ack: unknown) => {
      const parsed = callInviteSchema.safeParse(rawPayload);
      if (!parsed.success || parsed.data.recipientId === userId) {
        replyAck(ack, { ok: false, error: 'Invalid call invite' });
        return;
      }

      const recipientOnline = presence.isOnline(parsed.data.recipientId);
      io.to(userRoom(parsed.data.recipientId)).emit('call:incoming', {
        callId: parsed.data.callId,
        callerId: userId,
        callerUsername: username,
        callType: parsed.data.callType,
        roomId: parsed.data.roomId,
        offer: parsed.data.offer,
      });

      if (fcm?.isEnabled()) {
        try {
          const { fcmToken, senderName } = await getUserPushTarget(
            db,
            parsed.data.recipientId,
            userId
          );
          if (fcmToken) {
            await fcm.sendToToken(fcmToken, {
              title: `Incoming ${parsed.data.callType} call`,
              body: `${senderName} is calling you on Patra`,
              highPriority: true,
              data: {
                type: 'call',
                callId: parsed.data.callId,
                callerId: userId,
                callerName: senderName,
                callerUsername: username,
                callType: parsed.data.callType,
                roomId: parsed.data.roomId ?? parsed.data.callId,
              },
            });
          }
        } catch {
          // Non-fatal push error
        }
      }

      replyAck(ack, { ok: true, recipientOnline });
    });

    socket.on('call:accept', (rawPayload: unknown) => {
      const parsed = callAcceptSchema.safeParse(rawPayload);
      if (!parsed.success) return;
      io.to(userRoom(parsed.data.callerId)).emit('call:accepted', {
        callId: parsed.data.callId,
        responderId: userId,
        roomId: parsed.data.roomId,
        answer: parsed.data.answer,
      });
    });

    socket.on('call:reject', (rawPayload: unknown) => {
      const parsed = callRejectSchema.safeParse(rawPayload);
      if (!parsed.success) return;
      io.to(userRoom(parsed.data.callerId)).emit('call:rejected', {
        callId: parsed.data.callId,
        responderId: userId,
        reason: parsed.data.reason ?? 'declined',
      });
    });

    socket.on('call:end', (rawPayload: unknown) => {
      const parsed = callEndSchema.safeParse(rawPayload);
      if (!parsed.success) return;
      io.to(userRoom(parsed.data.peerId)).emit('call:ended', {
        callId: parsed.data.callId,
        endedBy: userId,
      });
    });

    socket.on('call:ice-candidate', (rawPayload: unknown) => {
      const parsed = iceCandidateSchema.safeParse(rawPayload);
      if (!parsed.success) return;
      io.to(userRoom(parsed.data.peerId)).emit('call:ice-candidate', {
        callId: parsed.data.callId,
        senderId: userId,
        candidate: parsed.data.candidate,
      });
    });

    socket.on('disconnect', async () => {
      const becameOffline = presence.removeSocket(userId, socket.id);
      if (becameOffline) {
        const lastSeen = new Date();
        try {
          await db.query('UPDATE users SET last_seen_at = $1 WHERE id = $2', [
            lastSeen,
            userId,
          ]);
        } catch {
          // Ignore DB update errors on shutdown
        }
        socket.broadcast.emit('presence:update', {
          userId,
          isOnline: false,
          lastSeenAt: lastSeen.toISOString(),
        });
      }
    });
  });

  return io;
}
