import http from 'http';
import cors from 'cors';
import express, { Express } from 'express';
import helmet from 'helmet';
import { Server as SocketIOServer } from 'socket.io';
import { AppConfig } from './config';
import { DbClient } from './db/pool';
import { createAuthRouter } from './routes/auth';
import { createCallsRouter } from './routes/calls';
import { createChatsRouter } from './routes/chats';
import { createMediaRouter } from './routes/media';
import { createUsersRouter } from './routes/users';
import { FcmSender, FcmService } from './services/fcm';
import { PresenceService } from './services/presence';
import { attachSocketServer } from './socket';

export interface PatraApp {
  app: Express;
  httpServer: http.Server;
  io: SocketIOServer;
  presence: PresenceService;
}

export function createPatraApp(
  db: DbClient,
  config: AppConfig,
  fcmSender?: FcmSender
): PatraApp {
  const app = express();
  const presence = new PresenceService();
  const fcm = fcmSender ?? new FcmService(config.firebaseServiceAccountJson);

  app.use(helmet({ crossOriginResourcePolicy: { policy: 'cross-origin' } }));
  app.use(
    cors({
      origin: config.corsOrigin === '*' ? '*' : config.corsOrigin.split(','),
    })
  );
  app.use(express.json({ limit: '1mb' }));

  app.get('/health', async (_req, res) => {
    try {
      await db.query('SELECT 1');
      res.json({ ok: true, service: 'patra-server' });
    } catch (err) {
      res.status(500).json({
        ok: false,
        error: err instanceof Error ? err.message : 'Database check failed',
      });
    }
  });

  let io: SocketIOServer | null = null;

  app.use('/uploads', express.static(config.uploadDir));
  app.use('/api/auth', createAuthRouter(db, config));
  app.use('/api/users', createUsersRouter(db, config, presence));
  app.use('/api/chats', createChatsRouter(db, config, presence, fcm, () => io));
  app.use('/api/media', createMediaRouter(config));
  app.use('/api/calls', createCallsRouter(config));

  const httpServer = http.createServer(app);
  io = attachSocketServer(httpServer, db, config, presence, fcm);

  return { app, httpServer, io, presence };
}
