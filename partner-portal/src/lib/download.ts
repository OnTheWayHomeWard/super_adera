import { apiBlob } from "./client";
import { saveBlob } from "./format";

/**
 * Opens a private file (a KYC document). The server answers either JSON {url} with a short-lived link (asked for with
 * Accept: application/json, because a fetch cannot follow a cross-origin redirect it can read) or the file itself.
 */
export async function openDocument(path: string, fallbackName: string): Promise<void> {
  const file = await apiBlob(path, { headers: { Accept: "application/json, */*" } });
  if (file.contentType.includes("application/json")) {
    const body = JSON.parse(await file.blob.text()) as { url?: string };
    if (body.url) {
      window.open(body.url, "_blank", "noopener,noreferrer");
      return;
    }
  }
  saveBlob(file.filename ?? fallbackName, file.blob);
}
