import fs from 'fs';
import path from 'path';
import dotenv from 'dotenv';

const envLocalPath = path.resolve(process.cwd(), '.env.local');
const envPath = path.resolve(process.cwd(), '.env');
if (fs.existsSync(envLocalPath)) {
  dotenv.config({ path: envLocalPath });
}
if (fs.existsSync(envPath)) {
  dotenv.config({ path: envPath });
}

export interface AppConfig {
  port: number;
  nodeEnv: string;
  databaseUrl: string;
  databaseSsl: boolean;
  jwtSecret: string;
  jwtExpiresIn: string;
  uploadDir: string;
  maxFileSizeMb: number;
  corsOrigin: string;
  firebaseServiceAccountJson: string | null;
  iceServersJson: string | null;
}

export function loadConfig(overrides: Partial<AppConfig> = {}): AppConfig {
  const nodeEnv = overrides.nodeEnv ?? process.env.NODE_ENV ?? 'development';
  const jwtSecret =
    overrides.jwtSecret ??
    process.env.JWT_SECRET ??
    (nodeEnv === 'production' ? '' : 'patra-dev-secret-change-in-production-32chars');

  if (!jwtSecret || jwtSecret.length < 16) {
    throw new Error('JWT_SECRET must be set and at least 16 characters long.');
  }

  const databaseUrl =
    overrides.databaseUrl ??
    process.env.DATABASE_URL ??
    'postgres://postgres:postgres@localhost:5432/patra';

  const databaseSsl =
    overrides.databaseSsl ??
    (process.env.DATABASE_SSL === 'true' ||
      (process.env.DATABASE_SSL !== 'false' &&
        (databaseUrl.includes('sslmode=require') ||
          databaseUrl.includes('.neon.tech'))));

  return {
    port: overrides.port ?? Number(process.env.PORT || 3000),
    nodeEnv,
    databaseUrl,
    databaseSsl,
    jwtSecret,
    jwtExpiresIn: overrides.jwtExpiresIn ?? process.env.JWT_EXPIRES_IN ?? '30d',
    uploadDir: path.resolve(
      overrides.uploadDir ?? process.env.UPLOAD_DIR ?? './uploads'
    ),
    maxFileSizeMb:
      overrides.maxFileSizeMb ?? Number(process.env.MAX_FILE_SIZE_MB || 20),
    corsOrigin: overrides.corsOrigin ?? process.env.CORS_ORIGIN ?? '*',
    firebaseServiceAccountJson:
      overrides.firebaseServiceAccountJson ??
      process.env.FIREBASE_SERVICE_ACCOUNT_JSON ??
      null,
    iceServersJson:
      overrides.iceServersJson ?? process.env.ICE_SERVERS_JSON ?? null,
  };
}
