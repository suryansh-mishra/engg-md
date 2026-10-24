import { MongoClient } from 'mongodb';
import type { CloudConfig } from './config';

let connection: Promise<MongoClient> | undefined;
export async function cloudDatabase(config: CloudConfig) {
  connection ??= new MongoClient(config.mongoUri, {
    maxPoolSize: 5, minPoolSize: 0, maxIdleTimeMS: 60_000,
    serverSelectionTimeoutMS: 10_000, connectTimeoutMS: 10_000, timeoutMS: 15_000,
  }).connect().catch((error: unknown) => { connection = undefined; throw error; });
  const client = await connection;
  return { client, db: client.db(config.database) };
}
