// Fails the build when a page in dist/ links to another page of the
// site, or an anchor on one, that was not built. Links to the site in the
// gateway's own Java sources are checked the same way: an error message
// that sends a user to the documentation must send them to a page and a
// heading that exist.
import {readdirSync, readFileSync, existsSync, statSync} from 'node:fs';
import path from 'node:path';
import {fileURLToPath} from 'node:url';

const DIST = path.resolve(process.argv[2] ?? 'dist');
const BASE = '/aether-gateway/';
const SITE = 'https://ashish-codejourney.github.io';
const MODULES = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..', '..', 'aether-gateway');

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

const problemsWith = (href, from, page) => {
  const [target, anchor] = href.split('#');
  const file = target === '' ? page : fileFor(target);
  if (!file) return [`${from} -> ${href} (no page)`];
  if (anchor && file.endsWith('.html') && !idsOf(file).has(decodeURIComponent(anchor))) {
    return [`${from} -> ${href} (no anchor)`];
  }
  return [];
};

const broken = htmlFiles(DIST).flatMap((page) => {
  const html = readFileSync(page, 'utf8');
  return [...html.matchAll(/<a\s[^>]*href="([^"]+)"/g)]
    .map((match) => match[1].replaceAll('&amp;', '&'))
    .filter((href) => href.startsWith(BASE) || href.startsWith('#'))
    .flatMap((href) => problemsWith(href, path.relative(DIST, page), page));
});

const javaFiles = (dir) =>
  readdirSync(dir, {withFileTypes: true}).flatMap((entry) => {
    const full = path.join(dir, entry.name);
    if (entry.isDirectory()) return javaFiles(full);
    return entry.name.endsWith('.java') ? [full] : [];
  });

const productionSources = readdirSync(MODULES, {withFileTypes: true})
  .filter((entry) => entry.isDirectory())
  .map((entry) => path.join(MODULES, entry.name, 'src', 'main', 'java'))
  .filter((dir) => existsSync(dir))
  .flatMap(javaFiles);

const siteLink = new RegExp(`${SITE}(${BASE}[\\w./#%-]*)`, 'g');
const brokenInSources = productionSources.flatMap((source) =>
  [...readFileSync(source, 'utf8').matchAll(siteLink)].flatMap((match) =>
    problemsWith(match[1].replace(/[.,]$/, ''), path.relative(MODULES, source)),
  ),
);

const unique = [...new Set([...broken, ...brokenInSources])];
if (unique.length > 0) {
  console.error(`${unique.length} broken internal link(s):\n${unique.join('\n')}`);
  process.exit(1);
}
console.log(`No broken internal links (${productionSources.length} Java sources checked for links to the site).`);
