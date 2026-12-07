import { Router } from 'express';
import { z } from 'zod';
import { AppConfig } from '../config';
import { DbClient } from '../db/pool';
import { AuthenticatedRequest, createAuthMiddleware } from '../middleware/auth';
import { PresenceService } from '../services/presence';
import { toPublicUser, UserRow } from '../types';
import { normalizePhone } from '../utils/phone';

const syncContactsSchema = z.object({
  phones: z.array(z.string().min(5).max(25)).max(1000),
});

export function createUsersRouter(
  db: DbClient,
  config: AppConfig,
  presence: PresenceService
): Router {
  const router = Router();
  const requireAuth = createAuthMiddleware(config.jwtSecret);

  router.use(requireAuth);

  router.get('/', async (req: AuthenticatedRequest, res) => {
    const rawSearch = typeof req.query.search === 'string' ? req.query.search.trim() : '';
    if (!rawSearch) {
      res.json({ users: [] });
      return;
    }

    const pattern = `%${rawSearch.toLowerCase()}%`;
    const normalizedPhone = normalizePhone(rawSearch);

    const result = await db.query<UserRow>(
      `SELECT * FROM users
       WHERE id <> $1
         AND (
           LOWER(username) LIKE $2
           OR LOWER(display_name) LIKE $2
           OR phone LIKE $3
         )
       ORDER BY display_name ASC
       LIMIT 25`,
      [req.userId, pattern, `%${normalizedPhone || rawSearch}%`]
    );

    res.json({
      users: result.rows.map((u) => toPublicUser(u, presence.isOnline(u.id))),
    });
  });

  router.post('/sync-contacts', async (req: AuthenticatedRequest, res) => {
    const parsed = syncContactsSchema.safeParse(req.body);
    if (!parsed.success) {
      res.status(400).json({ error: 'Invalid input', details: parsed.error.flatten() });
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
