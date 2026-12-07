import { createPatraApp } from './app';
import { loadConfig } from './config';
import { createPgPool, runMigrations } from './db/pool';

async function main(): Promise<void> {
  const config = loadConfig();
  const pool = createPgPool(config.databaseUrl, config.databaseSsl);

  await runMigrations(pool);
  const { httpServer } = createPatraApp(pool, config);

  httpServer.listen(config.port, () => {
    console.log(`Patra server listening on http://localhost:${config.port}`);
  });

  const shutdown = async () => {
    httpServer.close();
    await pool.end();
    process.exit(0);
  };

  process.on('SIGINT', shutdown);
  process.on('SIGTERM', shutdown);
}

main().catch((err) => {
  console.error('Failed to start Patra server:', err);
  process.exit(1);
});
