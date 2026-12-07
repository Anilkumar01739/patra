import crypto from 'crypto';
import { Router } from 'express';
import { z } from 'zod';
import { AppConfig } from '../config';
import { DbClient } from '../db/pool';
import { AuthenticatedRequest, createAuthMiddleware } from '../middleware/auth';
import { PresenceService } from '../services/presence';
import {
  ConversationRow,
  MessageRow,
  toPublicMessage,
  toPublicUser,
  UserRow,
} from '../types';

const createChatSchema = z.object({
  recipientId: z.string().uuid(),
});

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

export function createChatsRouter(
  db: DbClient,
  config: AppConfig,
  presence: PresenceService
): Router {
  const router = Router();
  const requireAuth = createAuthMiddleware(config.jwtSecret);

  router.use(requireAuth);

  router.get('/', async (req: AuthenticatedRequest, res) => {
    const userId = req.userId!;
    const convResult = await db.query<ConversationRow>(
      `SELECT * FROM conversations
       WHERE user_a_id = $1 OR user_b_id = $1
       ORDER BY updated_at DESC`,
      [userId]
    );

    const chats = await Promise.all(
      convResult.rows.map(async (conv) => {
        const otherId = conv.user_a_id === userId ? conv.user_b_id : conv.user_a_id;

        const [userRes, lastMsgRes, unreadRes] = await Promise.all([
          db.query<UserRow>('SELECT * FROM users WHERE id = $1 LIMIT 1', [otherId]),
          db.query<MessageRow>(
            `SELECT * FROM messages
             WHERE conversation_id = $1
             ORDER BY created_at DESC
             LIMIT 1`,
            [conv.id]
          ),
          db.query<{ count: string | number }>(
            `SELECT COUNT(*) AS count FROM messages
             WHERE conversation_id = $1
               AND sender_id <> $2
               AND status <> 'read'`,
            [conv.id, userId]
          ),
        ]);

        const otherUser = userRes.rows[0];
        const lastMessage = lastMsgRes.rows[0];
        const unreadCount = Number(unreadRes.rows[0]?.count ?? 0);

        return {
          id: conv.id,
          updatedAt:
            conv.updated_at instanceof Date
              ? conv.updated_at.toISOString()
              : new Date(conv.updated_at).toISOString(),
          otherUser: otherUser
            ? toPublicUser(otherUser, presence.isOnline(otherUser.id))
            : null,
          lastMessage: lastMessage ? toPublicMessage(lastMessage) : null,
          unreadCount,
        };
      })
    );

    res.json({ chats });
  });

  router.post('/', async (req: AuthenticatedRequest, res) => {
    const parsed = createChatSchema.safeParse(req.body);
    if (!parsed.success) {
      res.status(400).json({ error: 'Invalid recipientId' });
      return;
    }

    const userId = req.userId!;
    const { recipientId } = parsed.data;
    if (recipientId === userId) {
      res.status(400).json({ error: 'Cannot start a chat with yourself' });
      return;
    }

    const recipientRes = await db.query<UserRow>(
      'SELECT * FROM users WHERE id = $1 LIMIT 1',
      [recipientId]
    );
    const recipient = recipientRes.rows[0];
    if (!recipient) {
      res.status(404).json({ error: 'Recipient user not found' });
      return;
    }

    const conv = await getOrCreateConversation(db, userId, recipientId);
    res.status(201).json({
      chat: {
        id: conv.id,
        updatedAt:
          conv.updated_at instanceof Date
            ? conv.updated_at.toISOString()
            : new Date(conv.updated_at).toISOString(),
        otherUser: toPublicUser(recipient, presence.isOnline(recipient.id)),
      },
    });
  });

  router.get('/:chatId/messages', async (req: AuthenticatedRequest, res) => {
    const userId = req.userId!;
    const { chatId } = req.params;
    const limit = Math.min(Math.max(Number(req.query.limit || 50), 1), 100);
    const before = typeof req.query.before === 'string' ? req.query.before : null;

    const convRes = await db.query<ConversationRow>(
      'SELECT * FROM conversations WHERE id = $1 LIMIT 1',
      [chatId]
    );
    const conv = convRes.rows[0];
    if (!conv) {
      res.status(404).json({ error: 'Conversation not found' });
      return;
    }
    if (conv.user_a_id !== userId && conv.user_b_id !== userId) {
      res.status(403).json({ error: 'Access denied to this conversation' });
      return;
    }

    const msgRes = before
      ? await db.query<MessageRow>(
          `SELECT * FROM messages
           WHERE conversation_id = $1 AND created_at < $2
           ORDER BY created_at DESC
           LIMIT $3`,
          [chatId, new Date(before), limit]
        )
      : await db.query<MessageRow>(
          `SELECT * FROM messages
           WHERE conversation_id = $1
           ORDER BY created_at DESC
           LIMIT $2`,
          [chatId, limit]
        );

    const messages = msgRes.rows.reverse().map(toPublicMessage);
    res.json({ messages });
  });

  return router;
}
