# Aether Gateway docs site

[Astro](https://astro.build/) + [Starlight](https://starlight.astro.build/), configured to serve the repository's real `../docs/` folder directly (see `src/content.config.ts`'s comment) - the content here is not a copy, it's the same ADRs and design docs every source comment in the codebase already links to by that same path. Each top-level entry under `docs/` is symlinked individually into the content collection. The original planning material (a PRD and a phase-by-phase build plan) is not part of this repository; the requirement IDs, acceptance criteria, and milestones that source comments cite are indexed publicly in `docs/design/requirements.md`. Deployed to GitHub Pages by `.github/workflows/docs.yml` on every push to `trunk` that touches `docs/` or `docs-site/`.

Live: <https://ashish-codejourney.github.io/aether-gateway/>

## Local development

```bash
npm install
npm run dev   # live-reloading dev server at http://localhost:4321
```

## Build

```bash
npm run build   # static output in dist/, not committed (see .gitignore)
```

## Social card

The link-preview image (`public/img/social-card.jpg`, 1200x630, the `og:image` in `astro.config.mjs` and `src/pages/index.astro`) is rendered from `social-card/social-card.html`. Edit the HTML, then regenerate and commit the JPEG:

```bash
npm run social-card   # needs a local Chrome or Chromium (CHROME_PATH overrides) and network access for the fonts
```

It is not part of `npm run build`.

## Adding or editing content

Edit files under `../docs/` (the repository's real docs folder), not anything under `docs-site/`. New top-level folders need a new symlink added under `src/content/docs/docs/` and a corresponding sidebar group in `astro.config.mjs` - Starlight's sidebar groups aren't derived from the filesystem the way Docusaurus's `_category_.json` was. Link between pages with relative `.md` paths (`../cli.md#setup`) so they work on GitHub too; `src/plugins/docs-links.mjs` turns them into site URLs, and `npm run build` ends with `scripts/check-links.mjs`, which fails on any internal link or anchor that does not resolve.

## One-time GitHub setup this repo needs

`.github/workflows/docs.yml` builds and deploys automatically, but GitHub Pages itself needs to be pointed at "GitHub Actions" as its source once: **Settings → Pages → Build and deployment → Source → GitHub Actions**. Until that's set, the workflow builds successfully but the deploy step fails with a permissions error - this is a repo setting, not something the workflow file can set itself.
