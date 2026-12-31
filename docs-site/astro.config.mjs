// @ts-check
import {defineConfig} from 'astro/config';
import starlight from '@astrojs/starlight';
import starlightLlmsTxt from 'starlight-llms-txt';
import {satteri} from '@astrojs/markdown-satteri';
import {docsLinksPlugin} from './src/plugins/docs-links.mjs';

// GitHub Pages: project site at https://<org>.github.io/<repo>/
export default defineConfig({
  site: 'https://ashish-codejourney.github.io',
  base: '/aether-gateway/',
  // GitHub Pages serves a page at the address that ends in a slash and
  // redirects the one that does not, so links, canonical addresses and the
  // sitemap all name the slash form.
  trailingSlash: 'always',
  markdown: {
    processor: satteri({hastPlugins: [docsLinksPlugin({base: '/aether-gateway/'})]}),
  },

  integrations: [
    starlight({
      title: 'Aether Gateway',
      // Publishes /llms.txt, /llms-full.txt and /llms-small.txt for coding assistants.
      plugins: [starlightLlmsTxt()],
      description:
        'The LLM gateway for Java teams: self-hosted, OpenAI-compatible and MIT licensed. Any language can call it over HTTP, and Spring Boot applications can also embed it with the starter.',
      favicon: '/favicon.svg',
      logo: {
        light: './public/logo.svg',
        dark: './public/logo-dark.svg',
        alt: 'Aether Gateway',
        replacesTitle: true,
      },
      social: [
        {icon: 'github', label: 'GitHub', href: 'https://github.com/Ashish-CodeJourney/aether-gateway'},
      ],
      editLink: {
        baseUrl: 'https://github.com/Ashish-CodeJourney/aether-gateway/edit/trunk/docs/',
      },
      customCss: ['./src/styles/custom.css'],
      routeMiddleware: './src/routeData.ts',
      components: {
        ThemeProvider: './src/components/ThemeProvider.astro',
      },
      head: [
        {
          tag: 'link',
          attrs: {rel: 'icon', href: '/aether-gateway/favicon.ico', sizes: '32x32'},
        },
        {
          tag: 'link',
          attrs: {rel: 'apple-touch-icon', href: '/aether-gateway/apple-touch-icon.png'},
        },
        {
          tag: 'meta',
          attrs: {name: 'theme-color', content: '#FFFFFF'},
        },
        {
          tag: 'meta',
          attrs: {property: 'og:image', content: 'https://ashish-codejourney.github.io/aether-gateway/img/social-card.jpg'},
        },
        {
          tag: 'meta',
          attrs: {property: 'og:image:width', content: '1200'},
        },
        {
          tag: 'meta',
          attrs: {property: 'og:image:height', content: '630'},
        },
        {
          tag: 'meta',
          attrs: {property: 'og:image:alt', content: 'Aether Gateway: the LLM gateway for Java teams. Self-hosted, OpenAI-compatible, MIT.'},
        },
        {
          tag: 'meta',
          attrs: {property: 'og:type', content: 'website'},
        },
        {
          tag: 'meta',
          attrs: {name: 'twitter:card', content: 'summary_large_image'},
        },
        {
          tag: 'link',
          attrs: {rel: 'preload', href: '/aether-gateway/fonts/inter-latin.woff2', as: 'font', type: 'font/woff2', crossorigin: true},
        },
        {
          tag: 'link',
          attrs: {rel: 'preload', href: '/aether-gateway/fonts/space-grotesk-latin.woff2', as: 'font', type: 'font/woff2', crossorigin: true},
        },
        {
          tag: 'link',
          attrs: {rel: 'stylesheet', href: '/aether-gateway/fonts/fonts.css'},
        },
      ],
      sidebar: [
        {
          label: 'Start here',
          items: [
            {label: 'Introduction', link: '/docs/'},
            {label: 'Getting Started', link: '/docs/getting-started/'},
          ],
        },
        {
          label: 'Guides',
          items: [
            {label: 'Providers', link: '/docs/guides/providers/'},
            {label: 'Live verification', link: '/docs/guides/live-verification/'},
            {label: 'API', link: '/docs/guides/api/'},
            {label: 'Routing', link: '/docs/guides/routing/'},
            {label: 'Caching', link: '/docs/guides/caching/'},
            {label: 'Cost', link: '/docs/guides/cost/'},
            {label: 'Security', link: '/docs/guides/security/'},
            {label: 'Agents', link: '/docs/guides/agents/'},
            {label: 'Prompts', link: '/docs/guides/prompts/'},
            {label: 'Observability', link: '/docs/guides/observability/'},
            {label: 'Admin API', link: '/docs/guides/admin-api/'},
            {label: 'Deploying', link: '/docs/guides/deploying/'},
            {label: 'Production checklist', link: '/docs/guides/production/'},
            {label: 'Spring AI', link: '/docs/guides/spring-ai/', badge: {text: 'Experimental', variant: 'caution'}},
          ],
        },
        {
          label: 'TestKit: test your LLM code',
          badge: {text: 'Experimental', variant: 'caution'},
          items: [
            {label: 'Quickstart', link: '/docs/guides/testkit-quickstart/'},
            {label: 'TestKit guide', link: '/docs/guides/testkit/'},
            {label: 'Scripting providers', link: '/docs/guides/testkit/#scripting-a-provider'},
            {label: 'Failures, time and resilience', link: '/docs/guides/testkit/#simulating-failures'},
            {label: 'Record and replay', link: '/docs/guides/testkit/#record-and-replay'},
            {label: 'In Spring tests', link: '/docs/guides/testkit-spring/'},
          ],
        },
        {
          label: 'Integrations',
          items: [
            {label: 'Overview', link: '/docs/integrations/'},
            {autogenerate: {directory: 'docs/integrations'}},
          ],
        },
        {
          label: 'Reference',
          items: [
            {label: 'CLI (aether)', link: '/docs/cli/'},
            {label: 'Configuration', link: '/docs/configuration/'},
            {label: 'Spring Boot starter', link: '/docs/spring-boot-starter/'},
          ],
        },
        {
          label: 'Help',
          items: [
            {label: 'Feature status', link: '/docs/guides/feature-status/'},
            {label: 'FAQ', link: '/docs/guides/faq/'},
            {label: 'Troubleshooting', link: '/docs/guides/troubleshooting/'},
          ],
        },
        {
          label: 'Internals',
          collapsed: true,
          items: [
            {label: 'Decisions (ADRs)', collapsed: true, items: [{autogenerate: {directory: 'docs/adr'}}]},
            {label: 'Design docs', collapsed: true, items: [{autogenerate: {directory: 'docs/design'}}]},
          ],
        },
        {
          label: 'Project',
          items: [
            {label: 'License (MIT)', link: 'https://github.com/Ashish-CodeJourney/aether-gateway/blob/trunk/LICENSE'},
            {
              label: 'Contributing',
              link: 'https://github.com/Ashish-CodeJourney/aether-gateway/blob/trunk/CONTRIBUTING.md',
            },
            {
              label: 'Code of Conduct',
              link: 'https://github.com/Ashish-CodeJourney/aether-gateway/blob/trunk/CODE_OF_CONDUCT.md',
            },
            {
              label: 'Security Policy',
              link: 'https://github.com/Ashish-CodeJourney/aether-gateway/blob/trunk/SECURITY.md',
            },
          ],
        },
      ],
    }),
  ],
});
