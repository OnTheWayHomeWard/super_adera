import { describe, expect, it } from "vitest";
import { MAX_UPLOAD_BYTES, sizeText, uploadProblem } from "./files";

describe("KYC upload checks", () => {
  it("accepts pdf, png and jpg up to 10 MB", () => {
    expect(uploadProblem({ name: "a.pdf", size: 1000, type: "application/pdf" })).toBeNull();
    expect(uploadProblem({ name: "a.JPG", size: 1000, type: "image/jpeg" })).toBeNull();
    expect(uploadProblem({ name: "a.png", size: MAX_UPLOAD_BYTES, type: "image/png" })).toBeNull();
    expect(uploadProblem({ name: "scan.jpeg", size: 10, type: "" })).toBeNull();
  });
  it("refuses other types, big files and no file", () => {
    expect(uploadProblem({ name: "a.docx", size: 10, type: "application/vnd.openxmlformats-officedocument.wordprocessingml.document" })).toMatch(/Only PDF/);
    expect(uploadProblem({ name: "a.gif", size: 10, type: "image/gif" })).toMatch(/Only PDF/);
    expect(uploadProblem({ name: "a.pdf", size: MAX_UPLOAD_BYTES + 1, type: "application/pdf" })).toMatch(/10 MB/);
    expect(uploadProblem(null)).toMatch(/Choose a file/);
  });
  it("sizes read well", () => {
    expect(sizeText(500)).toBe("500 B");
    expect(sizeText(2048)).toBe("2 KB");
    expect(sizeText(5 * 1024 * 1024)).toBe("5.0 MB");
    expect(sizeText(null)).toBe("-");
  });
});
