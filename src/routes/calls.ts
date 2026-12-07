import { Router } from 'express';
import { AppConfig } from '../config';
import { createAuthMiddleware } from '../middleware/auth';

export interface IceServerEntry {
  urls: string | string[];
  username?: string;
  credential?: string;
}

const DEFAULT_ICE_SERVERS: IceServerEntry[] = [
  {
    urls: [
      'stun:stun.l.google.com:19302',
      'stun:stun1.l.google.com:19302',
    ],
  },
];

export function parseIceServers(raw?: string | null): IceServerEntry[] {
  if (!raw || !raw.trim()) return DEFAULT_ICE_SERVERS;
  try {
    const parsed = JSON.parse(raw);
    if (Array.isArray(parsed) && parsed.length > 0) {
      return parsed as IceServerEntry[];
    }
  } catch {
    console.warn('Invalid ICE_SERVERS_JSON; falling back to default STUN servers.');
  }
  return DEFAULT_ICE_SERVERS;
}

export function createCallsRouter(config: AppConfig): Router {
  const router = Router();
  const requireAuth = createAuthMiddleware(config.jwtSecret);
  const iceServers = parseIceServers(config.iceServersJson);

  router.get('/ice-servers', requireAuth, (_req, res) => {
    res.json({ iceServers });
  });

  return router;
}
