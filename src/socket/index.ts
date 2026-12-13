import { Server as HttpServer } from 'http';
import { Server as SocketIOServer, Socket } from 'socket.io';
import { z } from 'zod';
import { AppConfig } from '../config';
import { DbClient } from '../db/pool';
import { FcmSender } from '../services/fcm';
import {
  getUserPushTarget,
  sendAndDispatchMessage,
  sendMessageInputSchema,
  userRoom,
} from '../services/messages';
import { PresenceService } from '../services/presence';
import { ConversationRow, MessageRow } from '../types';
import { verifyAccessToken } from '../utils/auth';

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

function replyAck(ack: unknown, payload: Record<string, unknown>): void {
  if (typeof ack === 'function') {
    (ack as AckFn)(payload);
  }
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
      const parsed = sendMessageInputSchema.safeParse(rawPayload);
      if (!parsed.success) {
        replyAck(ack, { ok: false, error: 'Invalid message payload' });
        return;
      }

      try {
        const message = await sendAndDispatchMessage({
          db,
          io,
          presence,
          fcm,
          senderId: userId,
          input: parsed.data,
          originSocketId: socket.id,
        });
        replyAck(ack, { ok: true, message });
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
