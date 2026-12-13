import { i18nText } from "./format";
import type { DocumentSlot, PartnerDocument } from "./types";

export interface Documents {
  requested: DocumentSlot[];
  uploaded: PartnerDocument[];
}

/**
 * GET /documents: {requested, uploaded} (also accepts {requests, documents} or one array where a row with status
 * REQUESTED is a slot).
 */
export function normalizeDocuments(raw: unknown): Documents {
  if (Array.isArray(raw)) {
    const rows = raw as (PartnerDocument & DocumentSlot)[];
    return { requested: rows.filter((r) => r.status === "REQUESTED"), uploaded: rows.filter((r) => r.status !== "REQUESTED") };
  }
  const body = (raw ?? {}) as Record<string, unknown>;
  const requested = (body.requested ?? body.requests ?? body.slots ?? []) as DocumentSlot[];
  const uploaded = (body.uploaded ?? body.documents ?? body.items ?? []) as PartnerDocument[];
  return { requested: Array.isArray(requested) ? requested : [], uploaded: Array.isArray(uploaded) ? uploaded : [] };
}

/** Slots still waiting for a file: not fulfilled, and no uploaded document points at them (unless that one was rejected). */
export function openSlots(docs: Documents): DocumentSlot[] {
  return docs.requested.filter((slot) => {
    if (slot.status && !["REQUESTED", "OPEN", "PENDING"].includes(slot.status)) return false;
    return !docs.uploaded.some((d) => d.requestId === slot.id && d.status !== "REJECTED");
  });
}

export function slotName(slot: DocumentSlot): string {
  return i18nText(slot.documentType?.name ?? "") || slot.title || slot.requestNote || slot.note || "Document";
}

/** Staff's note on a requested slot ("the 2026 one, please"). */
export function slotNote(slot: DocumentSlot): string | null {
  return slot.requestNote ?? slot.note ?? null;
}
