// The pages under docs/ link to each other the way GitHub renders them:
// relative `.md` paths (`../cli.md#setup`) or site paths without the
// base (`/docs/integrations/`). This plugin turns both into the URLs the
// built site serves (honouring a page's `slug:` frontmatter, and ending in
// a slash, which is the address GitHub Pages answers without a redirect), and sends
// relative links that leave docs/ (examples, console, the README) to the
// file on GitHub.
import {existsSync, readFileSync} from 'node:fs';
import path from 'node:path';
import {fileURLToPath} from 'node:url';

const REPO_BLOB = 'https://github.com/Ashish-CodeJourney/aether-gateway/blob/trunk/';
const EXTERNAL = /^(?:[a-z][a-z0-9+.-]*:|\/\/|#)/i;

function locate(filePath) {
  const normalized = filePath.split(path.sep).join('/');
  const at = normalized.lastIndexOf('/docs/');
  if (at < 0) return undefined;
  return {root: normalized.slice(0, at + 1), docPath: normalized.slice(at + 1)};
}

function slugOf(file) {
  if (!existsSync(file)) return undefined;
  const frontmatter = readFileSync(file, 'utf8').match(/^---\n([\s\S]*?)\n---/);
  return frontmatter?.[1].match(/^slug:\s*['"]?([^'"\n]+)/m)?.[1].trim();
}

const HAS_EXTENSION = /\.[a-z0-9]+$/i;
const asPage = (url) => (url.endsWith('/') || HAS_EXTENSION.test(url) ? url : `${url}/`);

function pageUrl(base, root, docFile) {
  const slug = root ? slugOf(path.join(root, docFile)) : undefined;
  const route = slug ?? docFile.replace(/\.mdx?$/, '').replace(/(^|\/)index$/, '');
  return asPage(`${base}${route}`);
}

export function rewriteHref(href, {base, location}) {
  if (!href || EXTERNAL.test(href)) return href;
  const hashAt = href.indexOf('#');
  const target = hashAt < 0 ? href : href.slice(0, hashAt);
  const hash = hashAt < 0 ? '' : href.slice(hashAt);
  if (target.startsWith(base)) return href;
  if (target.startsWith('/')) return asPage(`${base}${target.slice(1)}`) + hash;
  if (!location) return href;
  const resolved = path.posix.normalize(path.posix.join(path.posix.dirname(location.docPath), target));
  if (!resolved.startsWith('docs/')) return `${REPO_BLOB}${resolved}${hash}`;
  if (/\.mdx?$/.test(resolved)) return pageUrl(base, location.root, resolved) + hash;
  return href;
}

export function docsLinksPlugin({base}) {
  return {
    name: 'aether-docs-links',
    element: {
      filter: ['a'],
      visit(node, ctx) {
        const href = node.properties?.href;
        if (typeof href !== 'string') return;
        const location = ctx.fileURL ? locate(fileURLToPath(ctx.fileURL)) : undefined;
        const rewritten = rewriteHref(href, {base, location});
        if (rewritten !== href) ctx.setProperty(node, 'href', rewritten);
      },
    },
  };
}
