import { Router } from 'express';
import { z } from 'zod';
import { AppConfig } from '../config';
import { DbClient } from '../db/pool';
import { AuthenticatedRequest, createAuthMiddleware } from '../middleware/auth';
import { PresenceService } from '../services/presence';
import { toPublicUser, UserRow } from '../types';
import { normalizePhone } from '../utils/phone';

const syncContactsSchema = z.object({
  phones: z.array(z.string().max(60)).max(2000),
});

export function createUsersRouter(
  db: DbClient,
  config: AppConfig,
  presence: PresenceService
): Router {
  const router = Router();
  const requireAuth = createAuthMiddleware(config.jwtSecret);

  router.use(requireAuth);

  /**
   * Privacy-preserving lookup: returns no users when search is empty,
   * and matches only exact username (with or without @) or exact phone number.
   */
  router.get('/', async (req: AuthenticatedRequest, res) => {
    const rawSearch = typeof req.query.search === 'string' ? req.query.search.trim() : '';
    const cleanSearch = rawSearch.replace(/^@+/, '').trim();

    if (!cleanSearch) {
      res.json({ users: [] });
      return;
    }

    const exactUsername = cleanSearch.toLowerCase();
    const normalizedPhone = normalizePhone(cleanSearch);

    const result = await db.query<UserRow>(
      `SELECT * FROM users
       WHERE id <> $1
         AND (
           LOWER(username) = $2
           OR ($3 <> '' AND phone = $3)
         )
       LIMIT 5`,
      [req.userId, exactUsername, normalizedPhone]
    );

    res.json({
      users: result.rows.map((u) => toPublicUser(u, presence.isOnline(u.id))),
    });
  });

  router.post('/sync-contacts', async (req: AuthenticatedRequest, res) => {
    const parsed = syncContactsSchema.safeParse(req.body);
    if (!parsed.success) {
      res.status(400).json({ error: 'Invalid contacts payload' });
      return;
    }

    const normalized = Array.from(
      new Set(parsed.data.phones.map(normalizePhone).filter((p) => p.length >= 8))
    );

    if (normalized.length === 0) {
      res.json({ contacts: [] });
      return;
    }

    const placeholders = normalized.map((_, idx) => `$${idx + 2}`).join(', ');
    const result = await db.query<UserRow>(
      `SELECT * FROM users
       WHERE id <> $1 AND phone IN (${placeholders})
       ORDER BY display_name ASC`,
      [req.userId, ...normalized]
    );

    res.json({
      contacts: result.rows.map((u) => toPublicUser(u, presence.isOnline(u.id))),
    });
  });

  return router;
}
