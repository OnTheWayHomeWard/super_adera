/**
 * Bank account numbers are checked against the pattern staff set for the bank (a regular expression). The whole value
 * must match. A broken pattern from the server never blocks the partner: the server checks again anyway.
 */
export function accountNumberMatches(pattern: string | null | undefined, value: string): boolean {
  const v = value.trim();
  if (!v) return false;
  if (!pattern) return true;
  let re: RegExp;
  try {
    re = new RegExp(`^(?:${pattern.replace(/^\^/, "").replace(/\$$/, "")})$`);
  } catch {
    return true;
  }
  return re.test(v);
}

/** Spaces and dashes people type are not part of the number. */
export function cleanAccountNumber(value: string): string {
  return value.replace(/[\s-]/g, "");
}
