import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { render, screen } from "@testing-library/react";
import { MemoryRouter } from "react-router";
import { describe, expect, it } from "vitest";
import { MeProvider } from "../auth/MeContext";
import type { AppRole, Me } from "../lib/types";
import { menuKeyFor, PortalLayout } from "./PortalLayout";

function me(role: "OWNER" | "MEMBER", appRole: AppRole): Me {
  return {
    member: { id: "m", name: "Abebe", email: "abebe@example.com", role },
    partner: { id: "p", company: { legalName: "Shop PLC", tradeName: "Shop" }, status: "ACTIVE", kycStatus: "PENDING" },
    apps: [{ appId: "a1", slug: "shop", name: { en: "Shop" }, status: "LIVE", role: appRole }],
  };
}

function renderAs(value: Me) {
  return render(
    <QueryClientProvider client={new QueryClient()}>
      <MemoryRouter>
        <MeProvider value={{ me: value, refresh: async () => undefined, signOut: async () => undefined }}>
          <PortalLayout>
            <div>content</div>
          </PortalLayout>
        </MeProvider>
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

describe("menu by role", () => {
  it("the owner sees team and money", () => {
    renderAs(me("OWNER", "OWNER"));
    expect(screen.getByText("Team")).toBeInTheDocument();
    expect(screen.getByText("Money")).toBeInTheDocument();
    expect(screen.getAllByText("Shop").length).toBeGreaterThan(0);
  });
  it("a developer sees neither money nor team", () => {
    renderAs(me("MEMBER", "DEVELOPER"));
    expect(screen.queryByText("Team")).toBeNull();
    expect(screen.queryByText("Money")).toBeNull();
    expect(screen.getByText("Requests")).toBeInTheDocument();
    expect(screen.getByText("Security")).toBeInTheDocument();
  });
  it("finance sees money but not team", () => {
    renderAs(me("MEMBER", "FINANCE"));
    expect(screen.getByText("Money")).toBeInTheDocument();
    expect(screen.queryByText("Team")).toBeNull();
  });
  it("menu keys follow the first path part", () => {
    expect(menuKeyFor("/apps/1/users")).toBe("/apps");
    expect(menuKeyFor("/")).toBe("/");
    expect(menuKeyFor("/money/withdrawals")).toBe("/money");
  });
});
