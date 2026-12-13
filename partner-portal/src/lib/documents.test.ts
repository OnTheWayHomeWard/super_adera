import { describe, expect, it } from "vitest";
import { normalizeDocuments, openSlots, slotName } from "./documents";

describe("KYC documents", () => {
  it("reads {requested, uploaded} and a mixed array", () => {
    expect(normalizeDocuments({ requested: [{ id: "r" }], uploaded: [{ id: "d", title: "t", status: "APPROVED" }] }).uploaded).toHaveLength(1);
    const mixed = normalizeDocuments([{ id: "r", status: "REQUESTED" }, { id: "d", title: "t", status: "PENDING_REVIEW" }]);
    expect(mixed.requested.map((r) => r.id)).toEqual(["r"]);
    expect(mixed.uploaded.map((r) => r.id)).toEqual(["d"]);
    expect(normalizeDocuments(null)).toEqual({ requested: [], uploaded: [] });
  });

  it("a slot is open until a document that is not rejected is uploaded for it", () => {
    const docs = {
      requested: [
        { id: "s1", documentType: { id: "t", name: { en: "Trade license" } } },
        { id: "s2", note: "Bank letter" },
        { id: "s3", status: "FULFILLED" },
      ],
      uploaded: [
        { id: "d1", title: "x", status: "PENDING_REVIEW", requestId: "s1" },
        { id: "d2", title: "y", status: "REJECTED", requestId: "s2" },
      ],
    };
    expect(openSlots(docs).map(slotName)).toEqual(["Bank letter"]);
    expect(slotName(docs.requested[0])).toBe("Trade license");
  });
});
