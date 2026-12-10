// Fails the build when a page in dist/ links to another page of the
// site, or an anchor on one, that was not built.
import {readdirSync, readFileSync, existsSync, statSync} from 'node:fs';
import path from 'node:path';

const DIST = path.resolve(process.argv[2] ?? 'dist');
const BASE = '/aether-gateway/';

const htmlFiles = (dir) =>
  readdirSync(dir, {withFileTypes: true}).flatMap((entry) => {
    const full = path.join(dir, entry.name);
    if (entry.isDirectory()) return htmlFiles(full);
    return entry.name.endsWith('.html') ? [full] : [];
  });

const fileFor = (urlPath) => {
  const relative = decodeURIComponent(urlPath.slice(BASE.length)).replace(/\/$/, '');
  const candidates = [
    path.join(DIST, relative),
    path.join(DIST, relative, 'index.html'),
    path.join(DIST, `${relative}.html`),
  ];
  return candidates.find((candidate) => existsSync(candidate) && statSync(candidate).isFile());
};

const idsCache = new Map();
const idsOf = (file) => {
  if (!idsCache.has(file)) {
    const html = readFileSync(file, 'utf8');
    idsCache.set(file, new Set([...html.matchAll(/\sid="([^"]+)"/g)].map((match) => match[1])));
  }
  return idsCache.get(file);
};

const broken = htmlFiles(DIST).flatMap((page) => {
  const html = readFileSync(page, 'utf8');
  return [...html.matchAll(/<a\s[^>]*href="([^"]+)"/g)]
    .map((match) => match[1].replaceAll('&amp;', '&'))
    .filter((href) => href.startsWith(BASE) || href.startsWith('#'))
    .flatMap((href) => {
      const [target, anchor] = href.split('#');
      const file = target === '' ? page : fileFor(target);
      if (!file) return [`${path.relative(DIST, page)} -> ${href} (no page)`];
      if (anchor && file.endsWith('.html') && !idsOf(file).has(decodeURIComponent(anchor))) {
        return [`${path.relative(DIST, page)} -> ${href} (no anchor)`];
      }
      return [];
    });
});

const unique = [...new Set(broken)];
if (unique.length > 0) {
  console.error(`${unique.length} broken internal link(s):\n${unique.join('\n')}`);
  process.exit(1);
}
console.log('No broken internal links.');
