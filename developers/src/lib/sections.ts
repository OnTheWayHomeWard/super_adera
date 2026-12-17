/** The documentation sections, in the order they appear in the top bar. Folder name under src/content -> label. */
export interface Section {
  slug: string;
  label: string;
}

export const SECTIONS: Section[] = [
  { slug: "get-started", label: "Get started" },
  { slug: "portal", label: "Partner portal" },
  { slug: "mini-app", label: "Build your mini app" },
  { slug: "server-api", label: "Server API basics" },
  { slug: "notifications", label: "Notifications" },
  { slug: "activities", label: "Activities" },
  { slug: "payments", label: "Payments" },
  { slug: "testing", label: "Testing" },
  { slug: "reference", label: "Reference" },
];

export function sectionLabel(slug: string): string {
  return SECTIONS.find((s) => s.slug === slug)?.label ?? slug;
}
