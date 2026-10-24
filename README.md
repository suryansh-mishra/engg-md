# engg-md

An Astro engineering notebook with original lessons, diagrams, connected reading,
private notes, and an Excalidraw whiteboard.

**Live site:** <https://engg-md.vercel.app>

## Local development

Use Node.js 22 and Bun 1.2.10.

```sh
bun install --frozen-lockfile
bun run dev
```

Public reading and browser-local writing need no credentials. Optional cloud
configuration is documented in `.env.example` and `docs/deployment.md`.
Never commit `.env` files, Vercel configuration state, or account credentials.

## Delivery

- GitHub Actions checks types, real database/authentication behavior, the build,
  and browser workflows on pull requests and pushes to `main`.
- Vercel deploys `main` to production and creates branch/pull-request previews.
- Production credentials stay in Vercel; previews use browser-local storage.
- CI and Vercel run independently. Wait for both checks and the preview before
  merging; CI does not gate a direct production-branch push.

See [deployment details](docs/deployment.md) for setup and operating limits.
