import {defineRouteMiddleware} from '@astrojs/starlight/route-data';

type SidebarEntry = {type: string; href?: string; entries?: SidebarEntry[]};

// A sidebar link to a heading (`/docs/guides/testkit/#record-and-replay`)
// is given its trailing slash after the fragment. Put the fragment back
// at the end.
const withFragmentLast = (href: string): string => href.replace(/(#[^/]+)\/$/, '$1');

const fragmentLast = (entries: SidebarEntry[]): void =>
  entries.forEach((entry) => {
    if (entry.href) entry.href = withFragmentLast(entry.href);
    if (entry.entries) fragmentLast(entry.entries);
  });

export const onRequest = defineRouteMiddleware((context) => {
  const {editUrl, sidebar, pagination} = context.locals.starlightRoute;
  // The pages are read through symlinks into the repository's docs/ folder,
  // so Starlight's "Edit page" address names the symlink, which GitHub cannot
  // open. Point it at the file itself.
  if (editUrl) editUrl.pathname = editUrl.pathname.replace('/docs/src/content/docs/docs/', '/docs/');
  fragmentLast(sidebar);
  [pagination.prev, pagination.next].forEach((link) => {
    if (link) link.href = withFragmentLast(link.href);
  });
});
