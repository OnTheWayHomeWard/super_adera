import { en } from "./en";

/**
 * Every piece of text the portal shows lives in ./en.ts (one object, grouped by screen). An Amharic file with the same
 * shape can be added later (am.ts: `export const am: Strings = {...}`) and picked here by the member's language.
 */
export type Strings = typeof en;

export const s: Strings = en;

/** Fills "{name}" placeholders: fill("Hello {name}", { name: "Abebe" }) -> "Hello Abebe". Unknown placeholders stay as they are. */
export function fill(template: string, vars: Record<string, string | number | null | undefined> = {}): string {
  return template.replace(/\{(\w+)\}/g, (whole, key: string) => {
    const value = vars[key];
    return value === undefined || value === null ? whole : String(value);
  });
}

/** A label from a map, or the raw key when there is none (new server values still show something). */
export function label(map: Record<string, string>, key: string | null | undefined): string {
  if (!key) return "-";
  return map[key] ?? key;
}
