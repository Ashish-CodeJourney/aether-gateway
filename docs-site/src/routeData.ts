import {defineRouteMiddleware} from '@astrojs/starlight/route-data';

// The pages are read through symlinks into the repository's docs/ folder,
// so Starlight's "Edit page" address names the symlink, which GitHub cannot
// open. Point it at the file itself.
export const onRequest = defineRouteMiddleware((context) => {
  const {editUrl} = context.locals.starlightRoute;
  if (editUrl) editUrl.pathname = editUrl.pathname.replace('/docs/src/content/docs/docs/', '/docs/');
});
