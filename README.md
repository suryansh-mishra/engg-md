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

## Java & Low-Level Design

The course lives at `/java-lld/`. Its canonical 99-lesson manifest is
`src/data/java-lld.ts`; original lesson sources and diagrams are in
`src/notebooks/java-lld/` and `public/images/notebooks/java-lld/`.
Java courses, documentation, and selected Baeldung articles are connected through
`/resources/#java`. Helsinki's MOOC is useful optional practice but is now marked
legacy and unmaintained by its publisher.

For the executable examples, install a real JDK 21 and Maven 3.9 or newer,
set `JAVA_HOME`, then run from the repository root:

```sh
bun run test:java-lld
bun run package:java-lld
python3 scripts/package-java-lld.py --check
```

The Java test command writes classes and reports to ignored `.java-lld-build/`,
outside Astro's public directory. Do not run a default-output Maven build inside
`public/` before building the website: Maven's `target/` is not a public asset.
The source-only ZIP is reproducible and is served at `/examples/java-lld.zip`.
No JDK is needed to read the course or run the Astro dev server.

## Delivery

- GitHub Actions checks types, real database/authentication behavior, Java 21
  examples, the downloadable source archive, the build, and browser workflows
  on pull requests and pushes to `main`.
- Vercel deploys `main` to production and creates branch/pull-request previews.
- Production credentials stay in Vercel; previews use browser-local storage.
- CI and Vercel run independently. Wait for both checks and the preview before
  merging; CI does not gate a direct production-branch push.

See [deployment details](docs/deployment.md) for setup and operating limits.
