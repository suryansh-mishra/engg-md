export interface CloudConfig {
  origin: string;
  secret: string;
  mongoUri: string;
  database: string;
  googleClientId: string;
  googleClientSecret: string;
}

export function cloudConfig(environment = process.env): CloudConfig | null {
  const enabled = environment.CLOUD_SYNC_ENABLED;
  if (!enabled || enabled === 'false') return null;
  if (enabled !== 'true') throw new Error('CLOUD_SYNC_ENABLED must be true or false.');
  const names = ['BETTER_AUTH_URL', 'BETTER_AUTH_SECRET', 'MONGODB_URI', 'GOOGLE_CLIENT_ID', 'GOOGLE_CLIENT_SECRET'] as const;
  for (const name of names) if (!environment[name]?.trim()) throw new Error(`Cloud sync requires ${name}.`);
  const url = new URL(environment.BETTER_AUTH_URL!);
  if (url.username || url.password || url.pathname !== '/' || url.search || url.hash
    || (url.protocol !== 'https:' && !(url.protocol === 'http:' && ['localhost', '127.0.0.1'].includes(url.hostname)))) {
    throw new Error('BETTER_AUTH_URL must be an HTTPS origin (HTTP localhost is allowed in development).');
  }
  if (environment.BETTER_AUTH_SECRET!.length < 32) throw new Error('BETTER_AUTH_SECRET must contain at least 32 characters.');
  if (!/^mongodb(?:\+srv)?:\/\//.test(environment.MONGODB_URI!)) throw new Error('MONGODB_URI must be a MongoDB connection string.');
  const database = environment.MONGODB_DATABASE || 'engg_md';
  if (!/^[a-zA-Z0-9_-]{1,63}$/.test(database)) throw new Error('MONGODB_DATABASE has an invalid name.');
  return {
    origin: url.origin, secret: environment.BETTER_AUTH_SECRET!, mongoUri: environment.MONGODB_URI!, database,
    googleClientId: environment.GOOGLE_CLIENT_ID!, googleClientSecret: environment.GOOGLE_CLIENT_SECRET!,
  };
}
