/// <reference types="vite/client" />

declare module "virtual:adera-pages" {
  const pages: import("./lib/types").PageMeta[];
  export default pages;
}

declare module "virtual:adera-search" {
  const docs: import("./lib/types").SearchDoc[];
  export default docs;
}

declare module "*.mdx" {
  import type { ComponentType } from "react";
  export const frontmatter: Record<string, unknown>;
  const MDXContent: ComponentType<{ components?: Record<string, unknown> }>;
  export default MDXContent;
}
