# Adera Developers

The documentation website for partner developers who build mini apps for the Adera super app.
Vite + React + TypeScript + MDX. Static build (`dist/`), no server needed.

## Run it

```bash
npm ci
npm run dev          # http://localhost:5180, reloads when a page changes
npm run build        # typecheck + link check + static build into dist/
npm run preview      # serve dist/ on http://localhost:4180
npm test             # vitest: navigation, page parsing, search index, link checker
npm run check-links  # only the link check (fast)
```

`npm run build` fails when a page links to a page or `#anchor` that does not exist, uses a component the site does
not have, has raw `<script>`/`<style>`/`<iframe>`, has no frontmatter `title`, or does not parse as MDX. The message
gives the file and line.

Vite refuses to run two builds of this folder at the same time ("Found another Vite build process"). Wait and retry.

## Add a page

A page is a file. Its address comes from its path:

| File | Address |
| --- | --- |
| `src/content/index.mdx` | `/` (home page) |
| `src/content/payments/index.mdx` | `/payments` |
| `src/content/payments/create.mdx` | `/payments/create` |

Every page starts with frontmatter:

```yaml
---
title: Send a notification        # page title (h1), sidebar, search, browser tab
description: One sentence.        # shown under the title and in search
order: 30                         # position in the section's sidebar (lower first)
group: Notifications              # optional sub-heading in the sidebar
---
```

Do not repeat the title as `# Title` in the body (it is dropped if you do). Start with text, then `##` sections:
`##` and `###` headings make the "On this page" list and get anchor links (`/payments/create#errors`; ids are the
heading text lower-cased with spaces as `-`; a repeated heading gets `-1`, `-2`).

Navigation is built from the files: the section tabs follow `src/lib/sections.ts`, the sidebar follows `order` and
`group`, previous / next follow the sidebar order across sections. A file or folder whose name starts with `_` is
routed but left out of navigation and search (for drafts and demos).

Links: always from the site root, `[Signing](/server-api/signing#the-three-headers)`. External links open in a new tab.

## Component cheat sheet

All components are available in every page without an import.

~~~mdx
<Callout type="info|tip|warning|danger" title="Optional title">Markdown here.</Callout>

<Steps>
<Step title="Sign in">Markdown, code blocks allowed.</Step>
<Step title="Create an app">...</Step>
</Steps>

```json title="Response 200" {2,4}
{ "id": "pay_1" }
```
(title optional; {2,4} or {2-5} highlights lines; add `wrap` to wrap long lines by default)

<CodeTabs>

```bash title="curl"
curl "$ADERA_API/v1/payments"
```

```js title="Node.js"
await fetch(`${ADERA_API}/v1/payments`);
```

</CodeTabs>
(the chosen tab is remembered across the whole site, by title)

<Endpoint method="POST" path="/v1/notifications" auth="Signed (ADERA-SIG-1)" />
({id} and :id path parts are highlighted; GET green, POST blue, PUT amber, PATCH purple, DELETE red)

<Exchange title="Real request and answer from the sandbox" status="201">

```http
POST /v1/notifications HTTP/1.1
...
```

```json
{ "id": "..." }
```

</Exchange>
(exactly two fences: request then response; side by side on wide screens)

<Params>

| Field | Type | Required | Description |
| --- | --- | --- | --- |
| `userId` | string | Yes | ... |

</Params>

<Badge tone="green|blue|amber|red|gray">Live</Badge>

<Cards>
<Card title="Permissions" href="/mini-app/permissions" icon="key">Short text.</Card>
</Cards>
(icons: key bell card bolt shield code users wallet flask book)

<Flow steps={["Your backend", "Adera", "Your page", "Super app"]} />

<Placeholder name="ADERA_API" />
(the selected environment's value; in code blocks write the literal $ADERA_API)
~~~

Leave a blank line between a component's opening tag and a fenced block or table inside it. `<Hero>` exists for the
home page only.

## How it is built

| Path | What |
| --- | --- |
| `tools/content.ts` | Reads the .mdx files: frontmatter, heading ids (same as rehype-slug), links, search text |
| `tools/vite-plugin-content.ts` | `virtual:adera-pages` (page list) and `virtual:adera-search` (search documents) |
| `tools/rehype-code.ts` | shiki highlighting at build time (github-light / github-dark-dimmed), fence meta |
| `tools/links.ts`, `tools/check-links-cli.ts` | The link and component check |
| `src/lib/nav.ts` | Sections, sidebar groups, previous / next |
| `src/mdx/` | The MDX components and code blocks |
| `src/layout/` | Top bar, sidebar, drawer, "On this page", page, home, 404 |
| `src/search/` | The search dialog (loaded on first use, with its index) |
| `src/styles/` | Tokens (light + dark), layout, content, components, search |

Each page is its own chunk, loaded when opened (and prefetched on hover). Theme: light by default, dark on request,
remembered in localStorage (`adera-dev-theme`); the OS setting is not followed. The environment badge switches the
values `<Placeholder>` shows (Sandbox or Production).

## Docker

```bash
docker build -t adera-developers .
docker run --rm -p 8080:8080 adera-developers   # http://localhost:8080
```

nginx (`nginx.conf`) serves `dist/` at the root path with an SPA fallback to `index.html`, a year of immutable
caching for the hashed `/assets/`, `no-cache` for everything else, gzip, and security headers
(`nginx-security-headers.conf`).

## Hosting

Live on staging at **https://developers.157-245-133-250.sslip.io** (public). CI (`.github/workflows/ci.yml`) runs
`npm test` and `npm run build` on every push; a push to `staging` builds the `adera-developers` image (this folder's
`Dockerfile`) and deploys it. Caddy (`deploy/staging/Caddyfile`) serves it over https; the container is not published
on its own port.
