import crypto from 'crypto';
import { Server as SocketIOServer } from 'socket.io';
import { z } from 'zod';
import { DbClient } from '../db/pool';
import {
  ConversationRow,
  MessagePublic,
  MessageRow,
  ReplyPreview,
  toPublicMessage,
} from '../types';
import { FcmSender } from './fcm';
import { PresenceService } from './presence';

export const sendMessageInputSchema = z
  .object({
    recipientId: z.string().uuid().optional(),
    conversationId: z.string().uuid().optional(),
    clientMsgId: z.string().max(120).optional(),
    type: z.enum(['text', 'image', 'video', 'audio', 'file']).default('text'),
    body: z.string().max(4000).nullable().optional(),
    mediaUrl: z.string().max(500).nullable().optional(),
    mediaMime: z.string().max(120).nullable().optional(),
    mediaSize: z.number().int().nonnegative().nullable().optional(),
    replyToId: z.string().uuid().nullable().optional(),
  })
  .refine(
    (data) =>
      (typeof data.body === 'string' && data.body.trim().length > 0) ||
      (typeof data.mediaUrl === 'string' && data.mediaUrl.trim().length > 0),
    { message: 'Either body or mediaUrl is required' }
  )
  .refine(
    (data) => Boolean(data.recipientId || data.conversationId),
    { message: 'recipientId or conversationId is required' }
  );

export type SendMessageInput = z.infer<typeof sendMessageInputSchema>;

export function userRoom(userId: string): string {
  return `user:${userId}`;
}

export function orderParticipantPair(id1: string, id2: string): [string, string] {
  return id1 < id2 ? [id1, id2] : [id2, id1];
}

export async function getOrCreateConversation(
  db: DbClient,
  userId1: string,
  userId2: string
): Promise<ConversationRow> {
  const [userA, userB] = orderParticipantPair(userId1, userId2);

  const existing = await db.query<ConversationRow>(
    'SELECT * FROM conversations WHERE user_a_id = $1 AND user_b_id = $2 LIMIT 1',
    [userA, userB]
  );

  if (existing.rows[0]) {
    return existing.rows[0];
  }

  const created = await db.query<ConversationRow>(
    `INSERT INTO conversations (id, user_a_id, user_b_id)
     VALUES ($1, $2, $3)
     RETURNING *`,
    [crypto.randomUUID(), userA, userB]
  );
  return created.rows[0];
}

export async function getUserPushTarget(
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

export async function hydrateMessagesWithReplies(
  db: DbClient,
  rows: MessageRow[]
): Promise<MessagePublic[]> {
  if (rows.length === 0) return [];

  const replyIds = Array.from(
    new Set(rows.map((r) => r.reply_to_id).filter((id): id is string => Boolean(id)))
  );

  const replyMap = new Map<string, ReplyPreview>();
  if (replyIds.length > 0) {
    const placeholders = replyIds.map((_, i) => `$${i + 1}`).join(', ');
    const replyRes = await db.query<{
      id: string;
      sender_id: string;
      display_name: string;
      type: MessageRow['type'];
      body: string | null;
    }>(
      `SELECT m.id, m.sender_id, u.display_name, m.type, m.body
       FROM messages m
       INNER JOIN users u ON u.id = m.sender_id
       WHERE m.id IN (${placeholders})`,
      replyIds
    );

    for (const r of replyRes.rows) {
      replyMap.set(r.id, {
        id: r.id,
        senderId: r.sender_id,
        senderName: r.display_name,
        type: r.type,
        body: r.body,
      });
    }
  }

  return rows.map((row) =>
    toPublicMessage(row, row.reply_to_id ? replyMap.get(row.reply_to_id) ?? null : null)
  );
}

async function resolveReplyPreview(
  db: DbClient,
  conversationId: string,
  replyToId: string | null | undefined
): Promise<{ validReplyToId: string | null; replyPreview: ReplyPreview | null }> {
  if (!replyToId) {
    return { validReplyToId: null, replyPreview: null };
  }

  const res = await db.query<{
    id: string;
    sender_id: string;
    display_name: string;
    type: MessageRow['type'];
    body: string | null;
  }>(
    `SELECT m.id, m.sender_id, u.display_name, m.type, m.body
     FROM messages m
     INNER JOIN users u ON u.id = m.sender_id
     WHERE m.id = $1 AND m.conversation_id = $2
     LIMIT 1`,
    [replyToId, conversationId]
  );

  const row = res.rows[0];
  if (!row) {
    return { validReplyToId: null, replyPreview: null };
  }

  return {
    validReplyToId: row.id,
    replyPreview: {
      id: row.id,
      senderId: row.sender_id,
      senderName: row.display_name,
      type: row.type,
      body: row.body,
    },
  };
}

export async function sendAndDispatchMessage(params: {
  db: DbClient;
  io: SocketIOServer | null;
  presence: PresenceService;
  fcm?: FcmSender;
  senderId: string;
  input: SendMessageInput;
  originSocketId?: string;
}): Promise<MessagePublic> {
  const { db, io, presence, fcm, senderId, input, originSocketId } = params;

  let conv: ConversationRow;
  let recipientId: string;

  if (input.conversationId) {
    const convRes = await db.query<ConversationRow>(
      'SELECT * FROM conversations WHERE id = $1 LIMIT 1',
      [input.conversationId]
    );
    const existingConv = convRes.rows[0];
    if (
      !existingConv ||
      (existingConv.user_a_id !== senderId && existingConv.user_b_id !== senderId)
    ) {
      throw new Error('Conversation not found');
    }
    conv = existingConv;
    recipientId =
      existingConv.user_a_id === senderId ? existingConv.user_b_id : existingConv.user_a_id;
  } else {
    recipientId = input.recipientId!;
    if (recipientId === senderId) {
      throw new Error('Cannot message yourself');
    }
    const recipientRes = await db.query<{ id: string }>(
      'SELECT id FROM users WHERE id = $1 LIMIT 1',
      [recipientId]
    );
    if (recipientRes.rows.length === 0) {
      throw new Error('Recipient not found');
    }
    conv = await getOrCreateConversation(db, senderId, recipientId);
  }

  const [dupRes, replyInfo] = await Promise.all([
    input.clientMsgId
      ? db.query<MessageRow>(
          'SELECT * FROM messages WHERE sender_id = $1 AND client_msg_id = $2 LIMIT 1',
          [senderId, input.clientMsgId]
        )
      : Promise.resolve(null),
    resolveReplyPreview(db, conv.id, input.replyToId),
  ]);

  if (dupRes?.rows[0]) {
    const [hydrated] = await hydrateMessagesWithReplies(db, [dupRes.rows[0]]);
    return hydrated;
  }

  const recipientOnline = presence.isOnline(recipientId);
  const now = new Date();
  const status = recipientOnline ? 'delivered' : 'sent';
  const deliveredAt = recipientOnline ? now : null;

  const inserted = await db.query<MessageRow>(
    `INSERT INTO messages (
       id, conversation_id, sender_id, client_msg_id, type,
       body, media_url, media_mime, media_size, status, reply_to_id, delivered_at, created_at
     )
     VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9, $10, $11, $12, $13)
     RETURNING *`,
    [
      crypto.randomUUID(),
      conv.id,
      senderId,
      input.clientMsgId ?? null,
      input.type,
      input.body?.trim() ?? null,
      input.mediaUrl ?? null,
      input.mediaMime ?? null,
      input.mediaSize ?? null,
      status,
      replyInfo.validReplyToId,
      deliveredAt,
      now,
    ]
  );

  const publicMsg = toPublicMessage(inserted.rows[0], replyInfo.replyPreview);

  if (io) {
    io.to(userRoom(recipientId)).emit('message:new', publicMsg);
    if (originSocketId) {
      io.to(userRoom(senderId)).except(originSocketId).emit('message:new', publicMsg);
    } else {
      io.to(userRoom(senderId)).emit('message:new', publicMsg);
    }
  }

  // Unhide conversation for both participants & update ordering without delaying ack
  void db
    .query(
      'UPDATE conversations SET updated_at = $1, hidden_a = FALSE, hidden_b = FALSE WHERE id = $2',
      [now, conv.id]
    )
    .catch(() => undefined);

  if (!recipientOnline && fcm?.isEnabled()) {
    void getUserPushTarget(db, recipientId, senderId)
      .then(({ fcmToken, senderName }) => {
        if (!fcmToken) return;
        return fcm.sendToToken(fcmToken, {
          title: senderName,
          body:
            input.body?.trim() ||
            (input.type === 'image' ? 'Sent a photo' : 'Sent an attachment'),
          data: {
            type: 'chat',
            conversationId: conv.id,
            senderId,
            senderName,
          },
        });
      })
      .catch(() => undefined);
  }

  return publicMsg;
}
