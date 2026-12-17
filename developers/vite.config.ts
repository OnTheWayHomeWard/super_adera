/// <reference types="vitest/config" />
import { fileURLToPath } from "node:url";
import mdx from "@mdx-js/rollup";
import react from "@vitejs/plugin-react";
import rehypeSlug from "rehype-slug";
import remarkFrontmatter from "remark-frontmatter";
import remarkGfm from "remark-gfm";
import remarkMdxFrontmatter from "remark-mdx-frontmatter";
import { defineConfig } from "vite";
import rehypeCode from "./tools/rehype-code.ts";
import contentPlugin from "./tools/vite-plugin-content.ts";

const root = fileURLToPath(new URL(".", import.meta.url));

export default defineConfig({
  plugins: [
    {
      enforce: "pre",
      ...mdx({
        providerImportSource: "@mdx-js/react",
        remarkPlugins: [remarkGfm, remarkFrontmatter, [remarkMdxFrontmatter, { name: "frontmatter" }]],
        rehypePlugins: [rehypeSlug, rehypeCode],
      }),
    },
    react({ include: /\.(mdx|js|jsx|ts|tsx)$/ }),
    contentPlugin(root),
  ],
  build: { chunkSizeWarningLimit: 1500 },
  server: { port: 5180 },
  preview: { port: 4180 },
  test: {
    include: ["tools/**/*.test.ts", "src/**/*.test.{ts,tsx}"],
    environment: "node",
  },
});
