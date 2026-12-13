import { act, render, screen } from "@testing-library/react";
import { afterEach, beforeAll, describe, expect, it } from "vitest";
import { setIdentity } from "../../lib/identity";
import type { Partner } from "../../lib/types";
import { OverviewTab } from "./tabs/OverviewTab";

const partner: Partner = {
  id: "p1",
  status: "ACTIVE",
  kycStatus: "PENDING",
  kycNote: null,
  company: { legalName: "Ride Fix PLC", tradeName: "RideFix", country: "ET" },
  owner: { memberId: "m1", name: "Abebe Kebede", email: "abebe@ridefix.et", phone: null, title: "CEO", invitedAt: "2026-12-14T10:00:00Z", lastSignInAt: null },
  apps: [],
  memberCount: 1,
  openRequests: 0,
  createdAt: "2026-12-14T10:00:00Z",
  updatedAt: "2026-12-14T10:00:00Z",
};
const noop = async () => undefined;

// Ant Design's responsive grid asks the browser for media queries; jsdom has none
beforeAll(() => {
  window.matchMedia ??= ((query: string) => ({ matches: false, media: query, onchange: null, addListener: () => {}, removeListener: () => {}, addEventListener: () => {}, removeEventListener: () => {}, dispatchEvent: () => false })) as never;
});
afterEach(() => act(() => setIdentity(null)));

describe("partner overview follows the role", () => {
  it("a VIEWER reads the company, KYC and owner without any write buttons", () => {
    act(() => setIdentity({ id: "s", role: "VIEWER" }));
    render(<OverviewTab partner={partner} reload={noop} />);
    expect(screen.getByText("Ride Fix PLC")).toBeInTheDocument();
    expect(screen.getByText("abebe@ridefix.et")).toBeInTheDocument();
    expect(screen.getByText("never signed in yet")).toBeInTheDocument();
    expect(screen.queryByRole("button")).toBeNull();
  });

  it("an ADMIN can edit, suspend, set KYC, resend the invite and replace the owner", () => {
    act(() => setIdentity({ id: "s", role: "ADMIN" }));
    render(<OverviewTab partner={partner} reload={noop} />);
    for (const name of ["Edit company", "Suspend partner", "Set KYC status", "Resend invite", "Replace owner"]) expect(screen.getByRole("button", { name })).toBeEnabled();
  });

  it("a suspended partner offers unsuspend instead", () => {
    act(() => setIdentity({ id: "s", role: "ADMIN" }));
    render(<OverviewTab partner={{ ...partner, status: "SUSPENDED" }} reload={noop} />);
    expect(screen.getByRole("button", { name: "Unsuspend partner" })).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Suspend partner" })).toBeNull();
  });
});
