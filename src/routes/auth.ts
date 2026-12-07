import crypto from 'crypto';
import { Router } from 'express';
import { z } from 'zod';
import { AppConfig } from '../config';
import { DbClient } from '../db/pool';
import { AuthenticatedRequest, createAuthMiddleware } from '../middleware/auth';
import { toPublicUser, UserRow } from '../types';
import { hashPassword, signAccessToken, verifyPassword } from '../utils/auth';
import { normalizePhone } from '../utils/phone';

const registerSchema = z.object({
  phone: z.string().min(7).max(20),
  username: z
    .string()
    .min(3)
    .max(30)
    .regex(/^[a-zA-Z0-9_]+$/, 'Username can only contain letters, numbers, and _'),
  displayName: z.string().min(1).max(60),
  password: z.string().min(6).max(128),
  about: z.string().max(160).optional(),
});

const loginSchema = z.object({
  identifier: z.string().min(3).max(60),
  password: z.string().min(1).max(128),
});

const updateProfileSchema = z.object({
  displayName: z.string().min(1).max(60).optional(),
  about: z.string().max(160).optional(),
  avatarUrl: z.string().max(500).nullable().optional(),
  fcmToken: z.string().max(500).nullable().optional(),
});

export function createAuthRouter(db: DbClient, config: AppConfig): Router {
  const router = Router();
  const requireAuth = createAuthMiddleware(config.jwtSecret);

  router.post('/register', async (req, res) => {
    const parsed = registerSchema.safeParse(req.body);
    if (!parsed.success) {
      res.status(400).json({ error: 'Invalid input', details: parsed.error.flatten() });
      return;
    }

    const normalizedPhone = normalizePhone(parsed.data.phone);
    if (normalizedPhone.length < 8) {
      res.status(400).json({ error: 'Invalid phone number' });
      return;
    }

    const username = parsed.data.username.toLowerCase();
    const existing = await db.query<{ id: string }>(
      'SELECT id FROM users WHERE phone = $1 OR username = $2 LIMIT 1',
      [normalizedPhone, username]
    );

    if (existing.rows.length > 0) {
      res.status(409).json({ error: 'Phone number or username already registered' });
      return;
    }

    const id = crypto.randomUUID();
    const passwordHash = hashPassword(parsed.data.password);
    const about = parsed.data.about?.trim() || 'Hey there! I am using Patra.';

    const inserted = await db.query<UserRow>(
      `INSERT INTO users (id, phone, username, display_name, about, password_hash)
       VALUES ($1, $2, $3, $4, $5, $6)
       RETURNING *`,
      [id, normalizedPhone, username, parsed.data.displayName.trim(), about, passwordHash]
    );

    const user = inserted.rows[0];
    const token = signAccessToken(
      { sub: user.id, username: user.username },
      config.jwtSecret,
      config.jwtExpiresIn
    );

    res.status(201).json({ token, user: toPublicUser(user, true) });
  });

  router.post('/login', async (req, res) => {
    const parsed = loginSchema.safeParse(req.body);
    if (!parsed.success) {
      res.status(400).json({ error: 'Invalid input', details: parsed.error.flatten() });
      return;
    }

    const rawIdentifier = parsed.data.identifier.trim();
    const asUsername = rawIdentifier.replace(/^@/, '').toLowerCase();
    const asPhone = normalizePhone(rawIdentifier);

    const result = await db.query<UserRow>(
      'SELECT * FROM users WHERE username = $1 OR phone = $2 LIMIT 1',
      [asUsername, asPhone]
    );

    const user = result.rows[0];
    if (!user || !verifyPassword(parsed.data.password, user.password_hash)) {
      res.status(401).json({ error: 'Invalid credentials' });
      return;
    }

    const token = signAccessToken(
      { sub: user.id, username: user.username },
      config.jwtSecret,
      config.jwtExpiresIn
    );

    res.json({ token, user: toPublicUser(user, true) });
  });

  router.get('/me', requireAuth, async (req: AuthenticatedRequest, res) => {
    const result = await db.query<UserRow>('SELECT * FROM users WHERE id = $1 LIMIT 1', [
      req.userId,
    ]);
    const user = result.rows[0];
    if (!user) {
      res.status(404).json({ error: 'User not found' });
      return;
    }
    res.json({ user: toPublicUser(user) });
  });

  router.patch('/me', requireAuth, async (req: AuthenticatedRequest, res) => {
    const parsed = updateProfileSchema.safeParse(req.body);
    if (!parsed.success) {
      res.status(400).json({ error: 'Invalid input', details: parsed.error.flatten() });
      return;
    }

    const updates: string[] = [];
    const values: unknown[] = [];

    if (parsed.data.displayName !== undefined) {
      values.push(parsed.data.displayName.trim());
      updates.push(`display_name = $${values.length}`);
    }
    if (parsed.data.about !== undefined) {
      values.push(parsed.data.about.trim());
      updates.push(`about = $${values.length}`);
    }
    if (parsed.data.avatarUrl !== undefined) {
      values.push(parsed.data.avatarUrl);
      updates.push(`avatar_url = $${values.length}`);
    }
    if (parsed.data.fcmToken !== undefined) {
      values.push(parsed.data.fcmToken);
      updates.push(`fcm_token = $${values.length}`);
    }

    if (updates.length === 0) {
      res.status(400).json({ error: 'No fields provided to update' });
      return;
    }

    values.push(req.userId);
    const result = await db.query<UserRow>(
      `UPDATE users SET ${updates.join(', ')} WHERE id = $${values.length} RETURNING *`,
      values
    );

    const user = result.rows[0];
    if (!user) {
      res.status(404).json({ error: 'User not found' });
      return;
    }

    res.json({ user: toPublicUser(user) });
  });

  return router;
}
