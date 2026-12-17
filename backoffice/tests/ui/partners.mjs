// Browser walk-through of the partner and money screens (Playwright). Run with:
//   SCRIPT=partners.mjs ROLE=ADMIN bash tests/ui/run.sh      (and ROLE=VIEWER, ROLE=SUPER_ADMIN)
// Needs partner-service and payment-service behind the gateway. ADMIN: creates a partner "UI test partner <random>"
// (there is no delete, so it stays; the owner email is <random>@ui-test.adera.local and gets an invitation in Mailpit),
// adds a document type if there is none, requests a document, sets KYC, and DECLINES the first pending partner request
// if there is one (DECIDE=0 to only open the dialog). VIEWER: the same screens read only. Screenshots: tests/ui/out/partners-*.png
import { chromium } from "playwright";
import { createHmac } from "node:crypto";
import { existsSync, readFileSync } from "node:fs";

const GATEWAY = process.env.GATEWAY_URL ?? "http://127.0.0.1:9080";
const EMAIL = process.env.STAFF_EMAIL;
const ROLE = process.env.ROLE ?? "ADMIN";
const BASE = `${GATEWAY}/backoffice`;
const OUT = "/work/out";
const stateName = ".staff-totp-" + EMAIL.toLowerCase().replace(/[^a-z0-9]/g, "_") + ".json";
const stateFile = existsSync("/e2e/" + stateName) ? "/e2e/" + stateName : "/work/out/" + stateName;
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

function b32(text) {
  const a = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
  let bits = "";
  for (const c of text.toUpperCase().replace(/=+$/, "")) bits += a.indexOf(c).toString(2).padStart(5, "0");
  const out = [];
  for (let i = 0; i + 8 <= bits.length; i += 8) out.push(parseInt(bits.slice(i, i + 8), 2));
  return Buffer.from(out);
}
function totp(secret) {
  const c = Buffer.alloc(8);
  c.writeBigUInt64BE(BigInt(Math.floor(Date.now() / 30000)));
  const d = createHmac("sha1", b32(secret)).update(c).digest();
  const o = d[d.length - 1] & 15;
  return String((d.readUInt32BE(o) & 0x7fffffff) % 1000000).padStart(6, "0");
}
async function emailedCode() {
  for (let i = 0; i < 20; i++) {
    const r = await fetch(`http://127.0.0.1:8085/dev/messages?to=${encodeURIComponent(EMAIL)}`);
    const list = await r.json().catch(() => []);
    const hit = list[0] && /\b(\d{6})\b/.exec(`${list[0].subject ?? ""} ${list[0].body ?? ""}`);
    if (hit) return hit[1];
    await sleep(1000);
  }
  throw new Error("no emailed code");
}
const results = [];
async function step(page, name, fn) {
  const file = `partners-${ROLE.toLowerCase()}-${String(results.length + 1).padStart(2, "0")}-${name.replace(/[^a-z0-9]+/gi, "-").toLowerCase()}`;
  try {
    await fn();
    await page.screenshot({ path: `${OUT}/${file}.png`, fullPage: true });
    results.push({ name, ok: true });
    console.log(`  ok  ${name}`);
  } catch (e) {
    await page.screenshot({ path: `${OUT}/FAIL-${file}.png`, fullPage: true }).catch(() => undefined);
    results.push({ name, ok: false });
    console.log(`FAIL  ${name}: ${String(e).split("\n")[0]}`);
    // a dialog left open by a failed step would block the next steps
    for (let i = 0; i < 2; i++) await page.keyboard.press("Escape").catch(() => undefined);
  }
}

const writer = ROLE === "ADMIN" || ROLE === "SUPER_ADMIN";
const browser = await chromium.launch();
const page = await (await browser.newContext({ viewport: { width: 1440, height: 900 } })).newPage();

await step(page, "sign in", async () => {
  await fetch("http://127.0.0.1:8085/dev/messages", { method: "DELETE" });
  await page.goto(`${BASE}/login`);
  await page.getByLabel("Work email").fill(EMAIL);
  await page.getByRole("button", { name: "Send me a code" }).click();
  await page.getByLabel("6-digit code").fill(await emailedCode());
  await page.getByRole("button", { name: "Continue" }).click();
  const secret = JSON.parse(readFileSync(stateFile, "utf8")).secret;
  for (let attempt = 0; attempt < 3; attempt++) {
    await page.getByLabel("Authenticator code").fill(totp(secret));
    await page.getByRole("button", { name: "Sign in" }).click();
    const done = page.getByRole("heading", { name: "Dashboard" });
    const limited = page.getByText("Too many sign-in attempts");
    await Promise.race([done.waitFor({ timeout: 20000 }), limited.waitFor({ timeout: 20000 })]);
    if (await done.isVisible()) return;
    await sleep(61000);
  }
  throw new Error("still rate limited after three tries");
});


const DECIDE = process.env.DECIDE !== "0";
const rand = Math.random().toString(36).slice(2, 8);
const company = `UI test partner ${rand}`;
const menu = (name) => page.locator(".ant-layout-sider").getByRole("link", { name, exact: true });
const openMoneyMenu = async () => {
  if (!(await menu("Withdrawals").isVisible())) await page.locator(".ant-layout-sider").getByText("Money", { exact: true }).click();
};
let partnerUrl = null;

await step(page, "Partners menu: list with status, KYC and search filters", async () => {
  await menu("Partners").click();
  await page.getByRole("heading", { name: "Partners", exact: true }).waitFor();
  await page.getByLabel("Search partners").waitFor();
  await page.getByRole("combobox", { name: "Status" }).waitFor();
  await page.getByRole("combobox", { name: "KYC" }).waitFor();
  await page.locator(".ant-table").waitFor();
  const newButton = await page.getByRole("button", { name: "New partner" }).count();
  if (writer && !newButton) throw new Error("an admin has no New partner button");
  if (!writer && newButton) throw new Error("a viewer has a New partner button");
});

if (writer) {
  await step(page, "new partner: required fields are checked, then created with its owner", async () => {
    await page.getByRole("button", { name: "New partner" }).click();
    await page.getByRole("heading", { name: "New partner" }).waitFor();
    await page.getByRole("button", { name: "Add partner and invite the owner" }).click();
    await page.getByText("Enter the registered company name").waitFor();
    await page.getByText("Enter the owner's email").waitFor();
    await page.getByLabel("Legal name").fill(`${company} PLC`);
    await page.getByLabel("Trade name").fill(company);
    await page.getByLabel("Registration number").fill(`REG-${rand}`);
    await page.getByLabel("Company email").fill(`info-${rand}@ui-test.adera.local`);
    await page.getByLabel("Owner's full name").fill("Ui Test Owner");
    await page.getByLabel("Owner's job title").fill("CEO");
    await page.getByLabel("Owner's email").fill(`${rand}@ui-test.adera.local`);
    await page.getByRole("button", { name: "Add partner and invite the owner" }).click();
    await page.getByRole("tab", { name: "Overview" }).waitFor({ timeout: 20000 });
    await page.getByText(`${rand}@ui-test.adera.local`).first().waitFor();
    partnerUrl = page.url().replace(/\?.*$/, "");
  });

  await step(page, "set KYC with a note", async () => {
    await page.getByRole("button", { name: "Set KYC status" }).click();
    const dialog = page.getByRole("dialog");
    // open the select like a person does (on its visible box), then pick the option from the open dropdown
    await dialog.locator(".ant-select-selector").first().click();
    await page.locator(".ant-select-dropdown:visible .ant-select-item-option[title='REJECTED']").click();
    if (!(await dialog.getByRole("button", { name: "Save KYC status" }).isDisabled())) throw new Error("REJECTED allowed without a note");
    await dialog.getByLabel("KYC note").fill("ui test: licence missing");
    await dialog.getByRole("button", { name: "Save KYC status" }).click();
    await page.getByText("Note: ").waitFor();
    await page.getByText("ui test: licence missing").waitFor();
  });

  await step(page, "document types: there is an active one (added if needed)", async () => {
    await page.goto(`${BASE}/partners/document-types`);
    await page.getByRole("heading", { name: "Document types" }).waitFor();
    await page.locator(".ant-table").waitFor();
    await sleep(500);
    const active = await page.getByRole("switch", { checked: true }).count();
    if (!active) {
      await page.getByRole("button", { name: "Add document type" }).click();
      const dialog = page.getByRole("dialog");
      await dialog.getByLabel("Name (English)").fill(`Trade licence (ui ${rand})`);
      await dialog.getByLabel("Description (optional)").fill("A clear scan of the current trade licence.");
      await dialog.getByRole("button", { name: "Save" }).click();
      await page.getByText(`Trade licence (ui ${rand})`).waitFor();
    }
  });

  await step(page, "request a document from the partner", async () => {
    if (!partnerUrl) throw new Error("no partner was created");
    await page.goto(`${partnerUrl}?tab=documents`);
    await page.getByRole("button", { name: "Request a document" }).click();
    const dialog = page.getByRole("dialog");
    await dialog.getByRole("combobox", { name: "Document type" }).click();
    await page.locator(".ant-select-item-option").first().click();
    await dialog.getByLabel("Note to the partner (optional)").fill("ui test: please upload");
    await dialog.getByRole("button", { name: "Request" }).click();
    await page.locator(".ant-table-row", { hasText: "REQUESTED" }).first().waitFor();
    await page.getByText("waiting for the partner").first().waitFor();
  });

  await step(page, "partner tabs: apps, members, requests, money", async () => {
    await page.getByRole("tab", { name: /^Apps/ }).click();
    await page.getByRole("combobox", { name: "App to link" }).waitFor();
    await page.getByRole("tab", { name: "Members" }).click();
    await page.getByText("Ui Test Owner").waitFor();
    await page.getByRole("tab", { name: /^Requests/ }).click();
    await page.getByText("Open in the requests queue").waitFor();
    await page.getByRole("tab", { name: "Money" }).click();
    await page.getByRole("link", { name: "Withdrawals" }).first().waitFor();
  });
} else {
  await step(page, "viewer: a partner opens read only", async () => {
    const first = page.locator(".ant-table-row a").first();
    if (!(await first.count())) return; // no partners yet
    await first.click();
    await page.getByRole("tab", { name: "Overview" }).waitFor();
    for (const name of ["Suspend partner", "Unsuspend partner", "Set KYC status", "Replace owner", "Edit company"]) {
      if (await page.getByRole("button", { name }).count()) throw new Error(`viewer has "${name}"`);
    }
    await page.getByRole("tab", { name: "Documents" }).click();
    await page.locator(".ant-table").waitFor();
    if (await page.getByRole("button", { name: /Request a document|Upload a document/ }).count()) throw new Error("viewer can request or upload documents");
  });
}

await step(page, "partner requests queue: filters, and a request in readable form", async () => {
  await menu("Partner requests").click();
  await page.getByRole("heading", { name: "Partner requests" }).waitFor();
  for (const f of ["Type", "Partner", "App"]) await page.getByRole("combobox", { name: f }).waitFor();
  await page.locator(".ant-table").waitFor();
  await sleep(800);
  const link = page.locator(".ant-table-row a[href*='/partner-requests/']").first();
  if (!(await link.count())) {
    console.log("      (no pending requests to open)");
    return;
  }
  await link.click();
  await page.getByText("Current", { exact: true }).or(page.getByText("The request has no values.")).first().waitFor();
  await page.getByText(/^Messages \(\d+\)$/).waitFor();
  if (!writer) {
    if (await page.getByRole("button", { name: /Approve and apply|Decline|Send reply/ }).count()) throw new Error("viewer can decide or reply");
    await page.getByText("Waiting for an admin to approve or decline.").waitFor();
    return;
  }
  await page.getByRole("button", { name: "Decline" }).click();
  const dialog = page.getByRole("dialog");
  const ok = dialog.getByRole("button", { name: "Decline" });
  if (!(await ok.isDisabled())) throw new Error("decline allowed without a reason");
  if (!DECIDE) {
    await dialog.getByRole("button", { name: "Cancel" }).click();
    return;
  }
  await dialog.getByRole("textbox").fill("UI walkthrough (backoffice): declined on purpose");
  await ok.click();
  await page.getByText("DECLINED").first().waitFor();
  await page.getByText("UI walkthrough (backoffice): declined on purpose").waitFor();
});

await step(page, "money overview", async () => {
  await openMoneyMenu();
  await menu("Overview").click();
  await page.getByRole("heading", { name: "Money", exact: true }).waitFor();
  await page.getByRole("heading", { name: "Per app" }).waitFor();
});

await step(page, "payments list with filters", async () => {
  await openMoneyMenu();
  await menu("Payments").click();
  await page.getByRole("heading", { name: "Payments" }).waitFor();
  for (const f of ["App", "Partner", "Currency", "Status"]) await page.getByRole("combobox", { name: f }).waitFor();
  await page.locator(".ant-table").waitFor();
  const first = page.locator(".ant-table-row a[href*='/money/payments/']").first();
  if (await first.count()) {
    await first.click();
    await page.getByText("Order reference").waitFor();
    await page.goBack();
  }
});

await step(page, "withdrawals queue: tabs", async () => {
  await openMoneyMenu();
  await menu("Withdrawals").click();
  await page.getByRole("heading", { name: "Withdrawals" }).waitFor();
  for (const t of ["Pending", "Approved", "Paid", "Rejected", "All"]) await page.getByRole("tab", { name: t, exact: true }).waitFor();
  await page.getByRole("tab", { name: "All", exact: true }).click();
  await page.locator(".ant-table").waitFor();
  if (!writer && (await page.getByRole("button", { name: /^Approve|Reject|Mark paid/ }).count())) throw new Error("viewer can decide withdrawals");
});

await step(page, "payout account approvals", async () => {
  await openMoneyMenu();
  await menu("Payout accounts").click();
  await page.getByRole("heading", { name: "Payout accounts" }).waitFor();
  await page.getByText("48 hours after approval").waitFor();
  await page.locator(".ant-table").waitFor();
});

await step(page, "banks", async () => {
  await openMoneyMenu();
  await menu("Banks").click();
  await page.getByRole("heading", { name: "Banks" }).waitFor();
  await page.locator(".ant-table").waitFor();
  const add = await page.getByRole("button", { name: "Add bank" }).count();
  if (writer !== !!add) throw new Error(`Add bank button shown: ${!!add}`);
  if (writer) {
    await page.getByRole("button", { name: "Add bank" }).click();
    const dialog = page.getByRole("dialog");
    await dialog.getByLabel("Account number rule (regular expression)").fill("([0-9");
    await dialog.getByRole("button", { name: "Save bank" }).click();
    await dialog.getByText("Not a valid regular expression.").waitFor();
    await dialog.getByRole("button", { name: "Cancel" }).click();
  }
});

await step(page, "payment settings", async () => {
  await openMoneyMenu();
  await menu("Payment settings").click();
  await page.getByRole("heading", { name: "Payment settings" }).waitFor();
  await page.getByText(/Payments run normally|Every new payment is refused/).waitFor();
  await page.getByText("General fee (all mini apps)").waitFor();
  if (ROLE === "SUPER_ADMIN") {
    // open the dialog only: stopping every payment would disturb other tests
    await page.getByRole("button", { name: /Stop all payments|Restart payments/ }).click();
    await page.getByRole("dialog").getByRole("button", { name: "Cancel" }).click();
  } else {
    await page.getByText("Only a super admin can stop all payments.").waitFor();
  }
  if (!writer) await page.getByText("Your role can view these settings but not change them.").waitFor();
  else await page.getByRole("button", { name: "Save payment settings" }).waitFor();
});

await step(page, "an app page names its partner", async () => {
  await page.goto(`${BASE}/apps`);
  await page.getByRole("heading", { name: "Mini apps" }).waitFor();
  const href = await page.locator('a[href*="/apps/"]').filter({ hasNotText: /New app/ }).first().getAttribute("href");
  await page.goto(`${GATEWAY}${href}`);
  await page.getByText(/Owned by|No partner owns this app yet/).waitFor();
});

await browser.close();
const failed = results.filter((r) => !r.ok).length;
console.log(`${results.length - failed} passed, ${failed} failed`);
process.exit(failed ? 1 : 0);
