// Renders social-card/social-card.html to public/img/social-card.jpg, the
// 1200x630 image link previews show (og:image in astro.config.mjs and
// src/pages/index.astro). Run with `npm run social-card` after editing the
// HTML; it is not part of `npm run build`.
//
// Needs a local Chrome or Chromium (set CHROME_PATH if it is not on PATH)
// and network access for the Google Fonts the site uses.
import {execFileSync} from 'node:child_process';
import {existsSync, mkdtempSync, rmSync} from 'node:fs';
import {tmpdir} from 'node:os';
import path from 'node:path';
import {fileURLToPath, pathToFileURL} from 'node:url';
import sharp from 'sharp';

const WIDTH = 1200;
const HEIGHT = 630;
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const source = path.join(root, 'social-card', 'social-card.html');
const output = path.join(root, 'public', 'img', 'social-card.jpg');

const onPath = (name) =>
  (process.env.PATH ?? '')
    .split(path.delimiter)
    .map((dir) => path.join(dir, name))
    .find((candidate) => existsSync(candidate));

const chrome =
  process.env.CHROME_PATH ??
  ['google-chrome', 'google-chrome-stable', 'chromium', 'chromium-browser', 'chrome'].map(onPath).find(Boolean);

if (!chrome) {
  console.error('No Chrome or Chromium found. Set CHROME_PATH to its executable.');
  process.exit(1);
}

const workDir = mkdtempSync(path.join(tmpdir(), 'aether-social-card-'));
const screenshot = path.join(workDir, 'card.png');

try {
  execFileSync(
    chrome,
    [
      '--headless=new',
      '--no-sandbox',
      '--hide-scrollbars',
      '--force-device-scale-factor=1',
      `--window-size=${WIDTH},${HEIGHT}`,
      '--virtual-time-budget=10000',
      `--user-data-dir=${path.join(workDir, 'profile')}`,
      `--screenshot=${screenshot}`,
      pathToFileURL(source).href,
    ],
    {stdio: 'ignore'},
  );

  const rendered = await sharp(screenshot).metadata();
  if (rendered.width !== WIDTH || rendered.height !== HEIGHT) {
    console.error(`Chrome rendered ${rendered.width}x${rendered.height}, expected ${WIDTH}x${HEIGHT}.`);
    process.exit(1);
  }

  await sharp(screenshot).jpeg({quality: 90, mozjpeg: true}).toFile(output);
  console.log(`Wrote ${path.relative(root, output)} (${WIDTH}x${HEIGHT}).`);
} finally {
  rmSync(workDir, {recursive: true, force: true});
}
