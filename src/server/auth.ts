import { betterAuth } from 'better-auth';
import { mongodbAdapter } from '@better-auth/mongo-adapter';
import type { Db, MongoClient } from 'mongodb';
import { cloudConfig, type CloudConfig } from './config';
import { cloudDatabase } from './database';

export function createAuth(config: CloudConfig, db: Db, client: MongoClient) {
  return betterAuth({
    appName: 'engg-md',
    baseURL: config.origin,
    secret: config.secret,
    trustedOrigins: [config.origin],
    advanced: { disableOriginCheck: false, disableCSRFCheck: false },
    database: mongodbAdapter(db, { client }),
    emailAndPassword: { enabled: false },
    socialProviders: {
      google: { clientId: config.googleClientId, clientSecret: config.googleClientSecret, prompt: 'select_account' },
    },
    account: { encryptOAuthTokens: true, accountLinking: { enabled: false } },
    session: { expiresIn: 60 * 60 * 24 * 30, updateAge: 60 * 60 * 24, cookieCache: { enabled: false } },
    rateLimit: { enabled: true, storage: 'database', window: 60, max: 100 },
  });
}

let authentication: Promise<ReturnType<typeof createAuth>> | undefined;
export function getAuth() {
  const config = cloudConfig();
  if (!config) throw new Error('Cloud sync is not enabled.');
  return authentication ??= cloudDatabase(config).then(({ db, client }) => createAuth(config, db, client))
    .catch((error: unknown) => { authentication = undefined; throw error; });
}
