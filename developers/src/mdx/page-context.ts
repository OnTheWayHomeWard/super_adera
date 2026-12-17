import { createContext, useContext } from "react";

/** The current page's frontmatter title (so a repeated "# Title" in the body can be dropped). */
export const PageTitleContext = createContext<string | undefined>(undefined);

export function usePageTitle(): string | undefined {
  return useContext(PageTitleContext);
}
