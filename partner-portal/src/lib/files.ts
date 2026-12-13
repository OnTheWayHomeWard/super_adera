import { s } from "../i18n";

export const MAX_UPLOAD_BYTES = 10 * 1024 * 1024;
export const ACCEPTED_TYPES = ["application/pdf", "image/png", "image/jpeg"];
export const ACCEPT_ATTR = ".pdf,.png,.jpg,.jpeg,application/pdf,image/png,image/jpeg";

/** Checks a KYC document before upload. null = fine, else the message to show. */
export function uploadProblem(file: { name: string; size: number; type: string } | null | undefined): string | null {
  if (!file) return s.company.fileRequired;
  const byName = /\.(pdf|png|jpe?g)$/i.test(file.name);
  if (!(ACCEPTED_TYPES.includes(file.type) || (!file.type && byName))) return s.company.fileType;
  if (file.size > MAX_UPLOAD_BYTES) return s.company.fileTooBig;
  return null;
}

export function sizeText(bytes: number | null | undefined): string {
  if (bytes === null || bytes === undefined) return "-";
  if (bytes < 1024) return `${bytes} B`;
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(0)} KB`;
  return `${(bytes / 1024 / 1024).toFixed(1)} MB`;
}
