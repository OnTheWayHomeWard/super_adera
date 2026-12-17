// Partner portal walk-through (Playwright): signs in as the owner of a temporary partner (emailed code + authenticator app)
// and visits every screen. Prints one line per step; screenshots go to /work/out. Exit code 1 when a step failed.
import { chromium } from "playwright";
import { createHmac } from "node:crypto";
import { existsSync, readFileSync, writeFileSync } from "node:fs";

const GATEWAY = process.env.GATEWAY_URL ?? "http://127.0.0.1:9080";
const EMAIL = process.env.PARTNER_EMAIL;
const BASE = `${GATEWAY}/partners`;
const OUT = "/work/out";
const DEV = "http://127.0.0.1:8085/dev/messages"; // notification-service's dev inbox (one-time codes)
const stateFile = `${OUT}/.partner-totp-${EMAIL.toLowerCase().replace(/[^a-z0-9]/g, "_")}.json`;
const tag = Math.random().toString(16).slice(2, 8);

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
let lastWindow = -1;
async function freshTotp(secret) {
  while (Math.floor(Date.now() / 30000) <= lastWindow) await sleep(1000);
  lastWindow = Math.floor(Date.now() / 30000);
  return totp(secret);
}
async function emailedCode() {
  for (let i = 0; i < 25; i++) {
    const r = await fetch(`${DEV}?to=${encodeURIComponent(EMAIL)}`);
    const list = await r.json().catch(() => []);
    for (const m of list) {
      const hit = /\b(\d{6})\b/.exec(`${m.subject ?? ""} ${m.body ?? ""}`);
      if (hit) return hit[1];
    }
    await sleep(1000);
  }
  throw new Error("no emailed code");
}

/** Clicks a sign-in button; when the gateway's 10-per-minute login limit answers, waits a minute and clicks again. */
async function submitWithRetry(page, buttonName) {
  for (let i = 0; i < 4; i++) {
    await page.getByRole("button", { name: buttonName }).click();
    const limited = page.getByText("Too many sign-in attempts");
    const outcome = await Promise.race([
      limited.waitFor({ timeout: 8000 }).then(() => "limited"),
      page.getByRole("button", { name: buttonName }).waitFor({ state: "detached", timeout: 8000 }).then(() => "moved"),
    ]).catch(() => "unknown");
    if (outcome !== "limited") return;
    console.log("      (gateway login limit: waiting 65 s)");
    await sleep(65000);
  }
}

const results = [];
let shot = 0;
async function step(page, name, fn, screenshot = true) {
  try {
    await fn();
    if (screenshot) await page.screenshot({ path: `${OUT}/${String(++shot).padStart(2, "0")}-${name.replace(/[^a-z0-9]+/gi, "-").toLowerCase()}.png`, fullPage: true });
    results.push({ name, ok: true });
    console.log(`  ok  ${name}`);
  } catch (e) {
    await page.screenshot({ path: `${OUT}/FAIL-${name.replace(/[^a-z0-9]+/gi, "-").toLowerCase()}.png`, fullPage: true }).catch(() => undefined);
    results.push({ name, ok: false, error: String(e).split("\n")[0] });
    console.log(`FAIL  ${name}: ${String(e).split("\n")[0]}`);
  }
}
const noErrorPanel = async (page) => {
  await sleep(700);
  const errors = await page.locator(".ant-alert-error").allInnerTexts();
  if (errors.length) throw new Error(`an error panel is showing: ${errors.join(" | ").slice(0, 200)}`);
};
const menu = (page, name) => page.locator(".ant-layout-sider .ant-menu").getByText(name, { exact: true }).click();
const tab = (page, name) => page.getByRole("tab", { name, exact: true }).click();

const browser = await chromium.launch();
const context = await browser.newContext({ viewport: { width: 1440, height: 900 } });
const page = await context.newPage();
page.setDefaultTimeout(15000);
const consoleErrors = [];
page.on("console", (m) => m.type() === "error" && consoleErrors.push(m.text()));
page.on("pageerror", (e) => consoleErrors.push(String(e)));
const memberEmail = `tempmember-${tag}@adera.local`;

await step(page, "open the portal, redirected to sign-in", async () => {
  await page.goto(`${BASE}/`);
  await page.waitForURL(/\/partners\/login/);
  await page.getByText("Partner sign-in").waitFor();
  await page.getByText("There are no passwords").waitFor();
});

await step(page, "email step, code sent, dev inbox hint", async () => {
  await fetch(DEV, { method: "DELETE" });
  await page.getByLabel("Work email").fill(EMAIL);
  await submitWithRetry(page, "Send me a code");
  await page.getByText("we emailed a 6-digit code").waitFor();
});

await step(page, "emailed code, then authenticator (QR enrolment the first time)", async () => {
  await page.getByLabel("6-digit code").fill(await emailedCode());
  await submitWithRetry(page, "Continue");
  const enrol = page.getByText("First time here");
  const totpStep = page.getByText("Enter the 6-digit code from your authenticator app");
  await Promise.race([enrol.waitFor({ timeout: 20000 }), totpStep.waitFor({ timeout: 20000 })]);
  if (await enrol.isVisible()) {
    await page.getByAltText("QR code for the authenticator app").waitFor();
    const secret = (await page.locator("code").filter({ hasText: /^[A-Z2-7]{16,}$/ }).first().innerText()).trim();
    await page.screenshot({ path: `${OUT}/00-enrol-authenticator.png`, fullPage: true });
    writeFileSync(stateFile, JSON.stringify({ email: EMAIL, secret }), { mode: 0o600 });
    await page.getByLabel("Code from the authenticator app").fill(await freshTotp(secret));
    await page.getByRole("button", { name: "Confirm and sign in" }).click();
    // depending on Kratos the session may need one more code after enrolment
    const again = page.getByLabel("Authenticator code");
    const home = page.getByText("Your mini apps");
    await Promise.race([again.waitFor({ timeout: 20000 }), home.waitFor({ timeout: 20000 })]);
    if (await again.isVisible()) {
      await again.fill(await freshTotp(secret));
      await submitWithRetry(page, "Sign in");
    }
  } else {
    if (!existsSync(stateFile)) throw new Error(`no stored authenticator secret for ${EMAIL} (${stateFile})`);
    const secret = JSON.parse(readFileSync(stateFile, "utf8")).secret;
    await page.getByLabel("Authenticator code").fill(await freshTotp(secret));
    await submitWithRetry(page, "Sign in");
  }
  await page.getByText("Your mini apps").waitFor({ timeout: 20000 });
});

if (!results.every((r) => r.ok)) {
  console.log("sign-in failed: the other steps are skipped");
  await browser.close();
  process.exit(1);
}

await step(page, "home: company, KYC with what is missing, apps with role, money, open requests", async () => {
  await page.getByText("KYC:").waitFor();
  await page.getByText(/Still needed: Trade licence/).waitFor();
  await page.getByText("Portal Test").first().waitFor();
  await page.getByText("Your role:").first().waitFor();
  await page.locator(".ant-card-head-title", { hasText: "Open requests" }).waitFor();
  await page.locator(".ant-card-head-title", { hasText: "Money" }).waitFor();
  const stored = await page.evaluate(() => ({ session: sessionStorage.getItem("adera.partners.session") !== null, local: localStorage.length }));
  if (!stored.session || stored.local !== 0) throw new Error(`token must be in sessionStorage only: ${JSON.stringify(stored)}`);
  await noErrorPanel(page);
});

await step(page, "mini apps list", async () => {
  await menu(page, "Mini apps");
  await page.getByRole("heading", { name: "Mini apps" }).waitFor();
});

await step(page, "app: overview", async () => {
  await page.getByRole("link", { name: /Portal Test/ }).first().click();
  await page.waitForURL(/\/partners\/apps\/[0-9a-f-]{36}/);
  await page.getByText("Allowed server IPs").first().waitFor();
  await page.getByText("Environments").first().waitFor();
  await noErrorPanel(page);
});

for (const [name, marker] of [
  ["Capabilities & permissions", "What your app may ask users for"],
  ["Limits & settings", "Notification limits"],
  ["Users", "never names, phone numbers or emails"],
  ["Reviews", "Average rating"],
  ["Reports", "Who reported is never shown"],
  ["Requests", "New request"],
  ["Money", "Card payments stay pending"],
]) {
  await step(page, `app tab: ${name}`, async () => {
    await tab(page, name);
    await page.getByText(marker).first().waitFor();
    await noErrorPanel(page);
  });
}

await step(page, "app: Adera's fee for this app (money tab, and limits when payments are set up)", async () => {
  await tab(page, "Money");
  await page.getByText(/Adera's fee on this app's new card payments: (USD|ETB) \d+(\.\d+)?%/).first().waitFor();
  await tab(page, "Limits & settings");
  await page.getByText("Notification limits").first().waitFor();
  if (await page.getByText("Allowed currencies").count()) await page.getByText("Adera's fee (card)").first().waitFor();
});

await step(page, "capability Request button opens the form filled in", async () => {
  await tab(page, "Capabilities & permissions");
  await page.locator("button", { hasText: /^Request$/ }).first().click();
  await page.waitForURL(/\/requests\/new\?/);
  await page.getByText("Ask Adera to let your app use a capability").waitFor();
});

await step(page, "new request: client checks, then sent", async () => {
  await page.getByRole("button", { name: "Send request" }).click();
  await page.getByText("Required").first().waitFor();
  await page.getByLabel("Why you need it (English)").fill("Show offers near you.");
  await page.getByLabel("Message to Adera").fill(`UI walkthrough ${tag}`);
  await page.getByRole("button", { name: "Send request" }).click();
  await page.waitForURL(/\/partners\/requests\/[0-9a-f-]{36}/, { timeout: 15000 });
  await page.getByText("Request sent").waitFor();
});

await step(page, "request detail: message thread, then cancel", async () => {
  await page.getByLabel("Write a message to Adera").fill("Thanks for looking.");
  await page.getByRole("button", { name: "Send", exact: true }).click();
  await page.getByText("Thanks for looking.").first().waitFor();
  await page.getByRole("button", { name: "Cancel request" }).click();
  await page.locator(".ant-popconfirm").getByRole("button", { name: "Cancel request" }).click();
  await page.getByText("Request cancelled").waitFor();
  await page.locator(".ant-tag", { hasText: "Cancelled" }).first().waitFor();
});

await step(page, "new request: IP list checked before sending", async () => {
  await menu(page, "Requests");
  await page.getByRole("button", { name: "New request" }).click();
  await page.getByLabel("Type").first().click();
  await page.locator(".ant-select-item-option", { hasText: "Server IPs" }).click();
  await page.getByLabel("Allowed IPs (one per line)").fill("203.0.113.10\nnot-an-ip");
  await page.getByRole("button", { name: "Send request" }).click();
  await page.getByText("Not an IP address or range: not-an-ip").waitFor();
});

await step(page, "requests list with filters", async () => {
  await menu(page, "Requests");
  await page.getByRole("heading", { name: "Requests" }).waitFor();
  await page.getByText("Grant a capability").first().waitFor();
  await noErrorPanel(page);
});

for (const [name, marker] of [
  ["Balances", "Card payments stay pending"],
  ["Transactions", "Download CSV"],
  ["Statement", "Every movement of money"],
  ["Withdrawals", "approved by Adera staff by hand"],
  ["Payout accounts", "Where Adera sends your money"],
]) {
  await step(page, `money: ${name}`, async () => {
    await menu(page, "Money");
    await tab(page, name);
    await page.getByText(marker).first().waitFor();
    await noErrorPanel(page);
  });
}

await step(page, "withdrawal form says why it cannot be sent (KYC not verified)", async () => {
  await tab(page, "Withdrawals");
  await page.getByRole("button", { name: "Request a withdrawal" }).click();
  await page.getByText("Withdrawals are possible once your company's KYC is verified").first().waitFor();
  await page.getByText(/Minimum: USD 20\.00/).waitFor();
  await page.locator(".ant-modal").getByRole("button", { name: "Cancel" }).click();
});

await step(page, "payout accounts: add ETB bank form shows the bank list", async () => {
  await tab(page, "Payout accounts");
  await page.getByRole("button", { name: "Add ETB bank account" }).click();
  await page.locator(".ant-modal").getByText("Account holder name").waitFor();
  await page.locator(".ant-modal").getByRole("button", { name: "Save" }).click();
  await page.locator(".ant-modal").getByText("Required").first().waitFor();
  await page.locator(".ant-modal").getByRole("button", { name: "Cancel" }).click();
  await page.getByRole("button", { name: "Connect Stripe for USD" }).waitFor();
});

await step(page, "team: add a member with a role per app", async () => {
  await menu(page, "Team");
  await page.getByText("What each role can do").click();
  await page.getByText("Handles money").waitFor();
  await page.getByRole("button", { name: "Add member" }).click();
  const modal = page.locator(".ant-modal");
  await modal.getByLabel("Name").fill("Temp Member");
  await modal.getByLabel("Email").fill(memberEmail);
  await modal.getByLabel("Mini app").first().click();
  await page.locator(".ant-select-item-option", { hasText: "Portal Test" }).click();
  await modal.getByLabel("Role").first().click();
  await page.locator(".ant-select-item-option", { hasText: "Finance" }).click();
  await modal.getByText("Handles money: sees balances").waitFor();
  await modal.getByRole("button", { name: "Save" }).click();
  await page.getByText("Member added").waitFor({ timeout: 15000 });
  await page.getByText(memberEmail).waitFor();
});

await step(page, "team: edit access, resend invite, remove", async () => {
  const row = page.locator("tr", { hasText: memberEmail });
  await row.getByRole("button", { name: "Edit access" }).click();
  const modal = page.locator(".ant-modal");
  await modal.getByLabel("Role").first().click();
  await page.locator(".ant-select-item-option", { hasText: "Viewer" }).click();
  await modal.getByRole("button", { name: "Save" }).click();
  await page.getByText("Access updated").waitFor();
  await row.getByText(/Viewer/).waitFor();
  await row.getByRole("button", { name: "Resend invite" }).click();
  await page.getByText("Invite sent again").waitFor();
  await row.getByRole("button", { name: "Remove" }).click();
  await page.locator(".ant-popconfirm").getByRole("button", { name: "Remove" }).click();
  await page.getByText("Member removed").waitFor();
});

await step(page, "company: details, edit contact fields", async () => {
  await menu(page, "Company & KYC");
  await page.getByText("Registration number").waitFor();
  await page.getByRole("button", { name: "Edit contact details" }).click();
  await page.locator(".ant-modal").getByLabel("Contact phone").fill("+251911000000");
  await page.locator(".ant-modal").getByRole("button", { name: "Save" }).click();
  await page.getByText("+251911000000").waitFor();
});

await step(page, "KYC: upload the requested document (PDF)", async () => {
  await page.getByText("Requested by Adera").waitFor();
  await page.locator(".ant-list-item", { hasText: "Trade licence" }).getByRole("button", { name: "Upload" }).click();
  const modal = page.locator(".ant-modal");
  const pdf = Buffer.from("%PDF-1.4\n1 0 obj<<>>endobj\ntrailer<<>>\n%%EOF\n");
  await modal.locator('input[type="file"]').setInputFiles({ name: "licence.pdf", mimeType: "application/pdf", buffer: pdf });
  await modal.locator(".ant-modal-footer .ant-btn-primary").click();
  await page.getByText("Uploaded. Adera will review it.").waitFor({ timeout: 15000 });
  await page.locator(".ant-table").getByText(/^(Uploaded|Waiting for review)$/).first().waitFor();
});

await step(page, "security: sessions, authenticator, team activity", async () => {
  await menu(page, "Security");
  await page.getByText("Where you are signed in").waitFor();
  await page.getByText("This device").waitFor();
  await page.getByRole("button", { name: "Set up a new authenticator app" }).waitFor();
  await page.getByText("Team activity").waitFor();
  await page.getByText("request.create").first().waitFor();
  await noErrorPanel(page);
});

await step(page, "small screen: menu in a drawer", async () => {
  await page.setViewportSize({ width: 390, height: 844 });
  await menu(page, "Home").catch(() => undefined);
  await page.goto(`${BASE}/`);
  await page.getByRole("button", { name: "Menu" }).click();
  await page.locator(".ant-drawer").getByText("Money").waitFor();
  await page.keyboard.press("Escape");
  await page.setViewportSize({ width: 1440, height: 900 });
});

await step(page, "sign out", async () => {
  await page.getByRole("button", { name: "Sign out" }).click();
  await page.waitForURL(/\/partners\/login/);
  await page.getByText("You are signed out").waitFor();
  const left = await page.evaluate(() => sessionStorage.getItem("adera.partners.session"));
  if (left) throw new Error("session token left in storage");
});

await browser.close();
const failed = results.filter((r) => !r.ok);
const realErrors = consoleErrors.filter((e) => !/Failed to load resource|status of 40[134]/.test(e));
if (realErrors.length) console.log(`console errors:\n  ${realErrors.slice(0, 10).join("\n  ")}`);
console.log(`\n${results.length - failed.length}/${results.length} steps passed`);
process.exit(failed.length ? 1 : 0);
