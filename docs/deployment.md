# Deploy engg-md

## Architecture

- Astro prerenders public reading pages, resources and the public graph.
- Vercel runs only the account, authentication and personal-storage APIs on demand.
- Better Auth handles Google OAuth and database-backed sessions.
- MongoDB Atlas stores accounts, sessions, progress, notes, highlights and Self pages.
- Signed-out visitors retain the existing browser-local notebook. Signing in selects
  the account notebook; it does not upload local writing automatically.
- Self offers an explicit browser-data import and portable JSON exports.

No framework migration, separate backend deployment, paid authentication provider,
or client-side database credentials are needed.

## GitHub delivery

The private source repository is `suryansh-mishra/engg-md`. `.github/workflows/ci.yml`
runs on pushes to `main`, pull requests, and manual dispatch. It uses Node.js 22,
Bun 1.2.10, the committed lockfile, a temporary MongoDB replica set, and Chromium.
It checks types, database/authentication behavior, builds, and browser workflows.
No Atlas, Google, or Vercel credentials are supplied to GitHub Actions.

The existing Vercel project connects to this repository through Vercel's GitHub
integration: `main` deploys to production, and other branches/pull requests produce
previews. Production secrets remain in Vercel's Production environment; previews
keep cloud sync disabled and do not access the production notebook database.
Commits must use an email associated with the connected GitHub account, such as
its verified GitHub noreply address. Vercel can block a build before it starts if
the commit author cannot be matched; changing the deployment token does not fix
the commit identity.

GitHub CI and Vercel's native builds run independently. A successful Vercel build
does not mean the GitHub tests passed, and CI alone does not prevent a direct push
to `main` from deploying. Prefer a pull request, wait for both CI and the preview,
then merge. Enforced private-repository branch protection may require a paid
GitHub plan; it is not enabled implicitly. Private Actions and Vercel Hobby have
usage limits; no paid upgrade is required for this setup.

## Free-tier constraints

Vercel Hobby is intended for personal/non-commercial projects, with usage limits.
MongoDB Atlas Free has storage and throughput limits. Free does not mean unlimited,
always available, or suitable for sensitive data. Keep exports.

- <https://vercel.com/docs/plans/hobby>
- <https://www.mongodb.com/docs/atlas/reference/free-shared-limitations/>

No paid upgrade is necessary for initial deployment. Do not enable paid tiers,
paid add-ons or unrestricted spending to follow these steps.

## Small deployment steps

### 1. Deploy public reading first

Sign into Vercel using your own account. Link this directory to a personal Hobby
project named `engg-md` (or an available variation), then deploy to production.
The CLI can deploy the directory directly; publishing a GitHub repository is not
required.

Leave `CLOUD_SYNC_ENABLED` unset or `false` initially. Reading and browser-local
tools work; the login page clearly reports that cloud login is not configured.
Record the stable production alias, not an individual preview/deployment URL.

The Vercel build automatically selects the Vercel adapter. Local builds use the
Node adapter so `bun run preview` can exercise the real APIs.

### 2. Create the free database

In MongoDB Atlas:

1. Create a project and choose the **Free** cluster, not Flex or Dedicated.
2. Choose a region near the Vercel function region.
3. Create a database user with a generated password and `readWrite` permission
   limited to the `engg_md` database. Do not reuse your Atlas account password.
4. Configure Network Access for your deployment's outbound connectivity.
   Vercel Hobby does not provide a fixed outbound IP by default. Broad Atlas
   network access is a security tradeoff, not a requirement to disable database
   authentication or TLS. Prefer restricted access when your hosting setup
   supports it; never use an unauthenticated public MongoDB server.
5. Copy the driver connection string into Vercel's **secret environment settings**.
   Replace and URL-encode the database password there. Never commit the URI or
   paste it into chat.

The application creates its indexes automatically using the database user's
permissions.

### 3. Create the Google OAuth application

In Google Cloud Console / Google Auth Platform:

1. Create or select a project; configure Branding and Audience for an external app.
2. Use the deployed site and `/privacy/` for the application/privacy links.
3. Create an OAuth client with application type **Web application**.
4. Add the production site origin under authorized JavaScript origins.
5. Add this exact authorized redirect URI:
   `https://YOUR-PRODUCTION-DOMAIN/api/auth/callback/google`.
6. Optionally add `http://localhost:4321` and
   `http://localhost:4321/api/auth/callback/google` for local development.
7. While the OAuth application is in Testing, add intended users as test users.
   To make sign-in generally available, publish the audience/application and
   complete any checks Google requests. Do not request Drive/Gmail scopes.

Configure the client ID and secret through Vercel, not source files.

### 4. Set production environment variables

| Variable | Value |
| --- | --- |
| `CLOUD_SYNC_ENABLED` | `true` |
| `BETTER_AUTH_URL` | Stable production HTTPS origin, without a path |
| `BETTER_AUTH_SECRET` | A cryptographically random secret of at least 32 characters |
| `MONGODB_URI` | Secret Atlas driver connection string |
| `MONGODB_DATABASE` | `engg_md` |
| `GOOGLE_CLIENT_ID` | Google Web application client ID |
| `GOOGLE_CLIENT_SECRET` | Secret Google client credential |

Generate the auth secret locally with a cryptographic generator. Do not print it
into a shared transcript. Keep it stable across deployments; changing it affects
sessions and encrypted OAuth tokens.

Set these for **Production**. Keep cloud sync disabled on arbitrary previews
unless that preview has its own exact OAuth origin/callback and isolated database.
Never use a wildcard trusted origin to make preview OAuth work.

### 5. Redeploy and verify

1. Redeploy after saving the environment settings.
2. Read a lesson while signed out; confirm it remains public.
3. Use Google sign-in. Save progress, one note and one highlight.
4. Open another browser/profile, sign in to the same Google account and confirm
   the saved notebook appears.
5. Sign in with a different account; confirm it starts with its own notebook.
6. In Self, explicitly import browser-local data only if you want those copies
   associated with the signed-in account.
7. Export a JSON backup. Sign out; account data must not be substituted with a
   local cache or shown to the next signed-in user.

## Local commands

```sh
bun install --frozen-lockfile
bun run dev
bun run check
bun run test:server
bun run build
bun run test
```

Copy `.env.example` to an ignored local `.env` only when configuring local cloud
login. Disabled cloud sync requires no credentials. The API reports failures
explicitly; it never silently changes a signed-in user to browser-local storage.

`bun run test:server` uses a temporary local MongoDB replica set, not Atlas.
Its first run downloads an official MongoDB test binary. It checks real sessions,
ownership, stale writes, highlight uniqueness and origin validation without a
Google account. Actual Google consent/redirect and cross-device deployment checks
still require the configured external accounts.

## Operational boundaries

- API responses containing account data are private and `no-store`.
- Every personal query is scoped to the verified session user.
- Writes also require the configured origin and the account identity expected by
  the browser, preventing a stale tab from saving into a different account.
- Revisions never repeat after deletion/restoration. Highlight uniqueness is
  enforced by a database index per user and passage.
- Notes and pages are limited to 256 KiB including JSON metadata. Whiteboards
  allow 2 MB of page data (up to 12 steps) with a 2.1 MB request boundary. Embedded
  whiteboard raster images count toward that limit; note images remain URLs.
  Personal writes are limited to 120 per minute
  per account. Lists paginate to stay within serverless response limits.
- Google login requests use Better Auth's database-backed rate limiting.
- MongoDB connections use a small shared pool per serverless instance.
