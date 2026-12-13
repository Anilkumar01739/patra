import { Router } from 'express';
import { Server as SocketIOServer } from 'socket.io';
import { z } from 'zod';
import { AppConfig } from '../config';
import { DbClient } from '../db/pool';
import { AuthenticatedRequest, createAuthMiddleware } from '../middleware/auth';
import { FcmSender } from '../services/fcm';
import {
  getOrCreateConversation,
  hydrateMessagesWithReplies,
  sendAndDispatchMessage,
  sendMessageInputSchema,
} from '../services/messages';
import { PresenceService } from '../services/presence';
import {
  ConversationRow,
  MessageRow,
  toPublicUser,
  UserRow,
} from '../types';

const createChatSchema = z.object({
  recipientId: z.string().uuid(),
});

function getClearedAtForUser(conv: ConversationRow, userId: string): Date | null {
  const raw = conv.user_a_id === userId ? conv.cleared_a_at : conv.cleared_b_at;
  if (!raw) return null;
  return raw instanceof Date ? raw : new Date(raw);
}

export function createChatsRouter(
  db: DbClient,
  config: AppConfig,
  presence: PresenceService,
  fcm?: FcmSender,
  getIo?: () => SocketIOServer | null
): Router {
  const router = Router();
  const requireAuth = createAuthMiddleware(config.jwtSecret);

  router.use(requireAuth);

  router.get('/', async (req: AuthenticatedRequest, res) => {
    const userId = req.userId!;
    const convResult = await db.query<ConversationRow>(
      `SELECT * FROM conversations
       WHERE (user_a_id = $1 AND hidden_a = FALSE)
          OR (user_b_id = $1 AND hidden_b = FALSE)
       ORDER BY updated_at DESC`,
      [userId]
    );

    const chats = await Promise.all(
      convResult.rows.map(async (conv) => {
        const otherId = conv.user_a_id === userId ? conv.user_b_id : conv.user_a_id;
        const clearedAt = getClearedAtForUser(conv, userId);

        const [userRes, lastMsgRes, unreadRes] = await Promise.all([
          db.query<UserRow>('SELECT * FROM users WHERE id = $1 LIMIT 1', [otherId]),
          clearedAt
            ? db.query<MessageRow>(
                `SELECT * FROM messages
                 WHERE conversation_id = $1 AND created_at > $2
                 ORDER BY created_at DESC
                 LIMIT 1`,
                [conv.id, clearedAt]
              )
            : db.query<MessageRow>(
                `SELECT * FROM messages
                 WHERE conversation_id = $1
                 ORDER BY created_at DESC
                 LIMIT 1`,
                [conv.id]
              ),
          clearedAt
            ? db.query<{ count: string | number }>(
                `SELECT COUNT(*) AS count FROM messages
                 WHERE conversation_id = $1
                   AND sender_id <> $2
                   AND status <> 'read'
                   AND created_at > $3`,
                [conv.id, userId, clearedAt]
              )
            : db.query<{ count: string | number }>(
                `SELECT COUNT(*) AS count FROM messages
                 WHERE conversation_id = $1
                   AND sender_id <> $2
                   AND status <> 'read'`,
                [conv.id, userId]
              ),
        ]);

        const otherUser = userRes.rows[0];
        const hydratedLast = lastMsgRes.rows[0]
          ? (await hydrateMessagesWithReplies(db, [lastMsgRes.rows[0]]))[0]
          : null;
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
          lastMessage: hydratedLast,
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
    if (
      (conv.user_a_id === userId && conv.hidden_a) ||
      (conv.user_b_id === userId && conv.hidden_b)
    ) {
      const col = conv.user_a_id === userId ? 'hidden_a' : 'hidden_b';
      await db.query(`UPDATE conversations SET ${col} = FALSE WHERE id = $1`, [conv.id]);
    }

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

  router.delete('/:chatId', async (req: AuthenticatedRequest, res) => {
    const userId = req.userId!;
    const { chatId } = req.params;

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

    const now = new Date();
    if (conv.user_a_id === userId) {
      await db.query(
        'UPDATE conversations SET hidden_a = TRUE, cleared_a_at = $1 WHERE id = $2',
        [now, chatId]
      );
    } else {
      await db.query(
        'UPDATE conversations SET hidden_b = TRUE, cleared_b_at = $1 WHERE id = $2',
        [now, chatId]
      );
    }

    res.json({ ok: true, chatId });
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

    const clearedAt = getClearedAtForUser(conv, userId);
    const conditions = ['conversation_id = $1'];
    const params: unknown[] = [chatId];

    if (before) {
      params.push(new Date(before));
      conditions.push(`created_at < $${params.length}`);
    }
    if (clearedAt) {
      params.push(clearedAt);
      conditions.push(`created_at > $${params.length}`);
    }
    params.push(limit);

    const msgRes = await db.query<MessageRow>(
      `SELECT * FROM messages
       WHERE ${conditions.join(' AND ')}
       ORDER BY created_at DESC
       LIMIT $${params.length}`,
      params
    );

    const messages = await hydrateMessagesWithReplies(db, msgRes.rows.reverse());
    res.json({ messages });
  });

  router.post('/:chatId/messages', async (req: AuthenticatedRequest, res) => {
    const userId = req.userId!;
    const { chatId } = req.params;
    const parsed = sendMessageInputSchema.safeParse({
      ...req.body,
      conversationId: chatId,
    });
    if (!parsed.success) {
      res.status(400).json({ error: 'Invalid message payload' });
      return;
    }

    try {
      const message = await sendAndDispatchMessage({
        db,
        io: getIo ? getIo() : null,
        presence,
        fcm,
        senderId: userId,
        input: parsed.data,
      });
      res.status(201).json({ message });
    } catch (err) {
      const msg = err instanceof Error ? err.message : 'Failed to send message';
      const status = msg === 'Conversation not found' ? 404 : 400;
      res.status(status).json({ error: msg });
    }
  });

  return router;
}
