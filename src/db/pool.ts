import fs from 'fs';
import path from 'path';
import { Pool, QueryResult, QueryResultRow } from 'pg';

export interface DbClient {
  query<T extends QueryResultRow = QueryResultRow>(
    text: string,
    params?: unknown[]
  ): Promise<QueryResult<T>>;
}

export function createPgPool(databaseUrl: string, ssl: boolean): Pool {
  return new Pool({
    connectionString: databaseUrl,
    ssl: ssl ? { rejectUnauthorized: false } : undefined,
  });
}

export async function runMigrations(db: DbClient): Promise<void> {
  const localSchema = path.join(__dirname, 'schema.sql');
  const sourceSchema = path.resolve(__dirname, '../../src/db/schema.sql');
  const schemaPath = fs.existsSync(localSchema) ? localSchema : sourceSchema;
  const sql = fs.readFileSync(schemaPath, 'utf8');
  await db.query(sql);
}
