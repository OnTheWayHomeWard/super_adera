import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { fireEvent, render, screen } from "@testing-library/react";
import { MemoryRouter } from "react-router";
import { beforeEach, describe, expect, it } from "vitest";
import { resetSessionCacheForTests } from "../lib/session";
import { LoginPage } from "./Login";

describe("sign-in page", () => {
  beforeEach(() => {
    sessionStorage.clear();
    resetSessionCacheForTests();
  });
  it("starts with the email step, no password field, and checks the address", async () => {
    render(
      <QueryClientProvider client={new QueryClient()}>
        <MemoryRouter>
          <LoginPage />
        </MemoryRouter>
      </QueryClientProvider>,
    );
    expect(screen.getByText("Partner sign-in")).toBeInTheDocument();
    expect(document.querySelector('input[type="password"]')).toBeNull();
    expect(screen.queryByText(/forgot/i)).toBeNull();
    fireEvent.change(screen.getByLabelText("Work email"), { target: { value: "not-an-email" } });
    fireEvent.click(screen.getByRole("button", { name: "Send me a code" }));
    expect(await screen.findByText("That does not look like an email address")).toBeInTheDocument();
  });
});
