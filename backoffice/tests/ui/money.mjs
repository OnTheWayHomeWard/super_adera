// Browser walk-through of one mini app's money in the dashboard (Playwright): the app's Payment tab (settings, its own
// fee, balances, transactions, withdrawals), the general fee on Money > Payment settings with the apps that have their own
// fee, and the app links of the Payments list. Run with:
//   SCRIPT=money.mjs ROLE=ADMIN bash tests/ui/run.sh      (and ROLE=VIEWER)
// APP_ID=<uuid> picks the app (default: the app of the newest payment, else the first app). ADMIN: when the app has no own
// USD card fee, sets 4.5% and puts it back to the general fee at once (both audited). FEE_EDIT=0 skips that.
// Screenshots: tests/ui/out/money-*.png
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
  const file = `money-${ROLE.toLowerCase()}-${String(results.length + 1).padStart(2, "0")}-${name.replace(/[^a-z0-9]+/gi, "-").toLowerCase()}`;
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


const menu = (name) => page.locator(".ant-layout-sider").getByRole("link", { name, exact: true });
const openMoneyMenu = async () => {
  if (!(await menu("Withdrawals").isVisible())) await page.locator(".ant-layout-sider").getByText("Money", { exact: true }).click();
};
let appId = process.env.APP_ID ?? null;

await step(page, "payments list: app filter, app links go to the app's Payment tab", async () => {
  await openMoneyMenu();
  await menu("Payments").click();
  await page.getByRole("heading", { name: "Payments" }).waitFor();
  await page.getByRole("combobox", { name: "App" }).waitFor();
  await page.locator(".ant-table").waitFor();
  await sleep(1000);
  const appLink = page.locator(".ant-table-row a[href*='tab=payment']").first();
  if (await appLink.count()) {
    const href = await appLink.getAttribute("href");
    if (!appId) appId = /\/apps\/([0-9a-f-]{36})/.exec(href)?.[1] ?? null;
  } else if (await page.locator(".ant-table-row").count()) {
    throw new Error("payment rows without an app link to the Payment tab");
  }
});

await step(page, "payment settings: general fee and the apps with their own fee", async () => {
  await openMoneyMenu();
  await menu("Payment settings").click();
  await page.getByRole("heading", { name: "Payment settings" }).waitFor();
  await page.getByText("General fee (all mini apps)").waitFor();
  await page.getByText("An app can have its own fee").waitFor();
  await page.getByText("Apps with their own fee").waitFor();
  await page.locator("[data-testid=apps-own-fee-card] .ant-table").waitFor();
});

if (!appId) {
  await step(page, "pick an app", async () => {
    await page.goto(`${BASE}/apps`);
    await page.getByRole("heading", { name: "Mini apps" }).waitFor();
    const href = await page.locator('a[href*="/apps/"]').filter({ hasNotText: /New app/ }).first().getAttribute("href");
    appId = /\/apps\/([0-9a-f-]{36})/.exec(href)?.[1] ?? null;
    if (!appId) throw new Error("no app to open");
  });
}

const feeCard = page.locator("[data-testid=app-fees-card]");
const usdRow = feeCard.locator(".ant-table-row").filter({ hasText: "USD" });

await step(page, "app Payment tab: five cards top to bottom", async () => {
  await page.goto(`${BASE}/apps/${appId}?tab=payment`);
  const titles = ["Payment settings", "Fees for this app", "Money", "Transactions", "Withdrawals"];
  for (const t of titles) await page.locator(".ant-card-head-title").getByText(t, { exact: true }).first().waitFor();
  const order = await page.locator(".ant-tabs-tabpane-active > .ant-space > .ant-space-item > .ant-card > .ant-card-head .ant-card-head-title").allInnerTexts();
  if (order.join("|") !== titles.join("|")) throw new Error(`cards in this order: ${order.join(", ")}`);
  await usdRow.waitFor();
  await usdRow.getByText(/General|Own fee/).waitFor();
  await page.locator("[data-testid=app-money-card]").getByText("Payments", { exact: true }).waitFor();
});

if (writer && process.env.FEE_EDIT !== "0") {
  await step(page, "admin: give the app its own 4.5% USD fee, then back to the general fee", async () => {
    if (await usdRow.getByText("Own fee").count()) {
      console.log("      (the app already has its own USD fee: left as it is)");
      return;
    }
    const input = usdRow.getByLabel("USD Card fee for this app");
    await input.fill("50.5");
    await usdRow.getByRole("button", { name: "Save" }).click();
    await usdRow.getByText(/0% to 50%/).waitFor();
    await input.fill("4.5");
    await usdRow.getByRole("button", { name: "Save" }).click();
    await usdRow.getByText("Own fee").waitFor();
    await usdRow.getByText("4.5%").first().waitFor();
    await page.screenshot({ path: `${OUT}/money-${ROLE.toLowerCase()}-own-fee-set.png`, fullPage: true });
    await usdRow.getByRole("button", { name: "Use general" }).click();
    await page.getByRole("dialog").getByRole("button", { name: "Use general" }).click();
    await usdRow.getByText("General", { exact: true }).waitFor();
    await page.goto(`${BASE}/apps/${appId}?tab=audit`);
    await page.getByText("app's own fee set: USD card 4.5%").first().waitFor({ timeout: 20000 });
    await page.getByText(/app's own fee USD card 4.5% removed/).first().waitFor();
    await page.goto(`${BASE}/apps/${appId}?tab=payment`);
    await usdRow.waitFor();
  });
} else if (!writer) {
  await step(page, "viewer: fees read only", async () => {
    await feeCard.getByText("Your role can view the fees but not change them.").waitFor();
    if (await feeCard.getByRole("spinbutton").count()) throw new Error("a viewer can type a fee");
    if (await feeCard.getByRole("button", { name: "Use general" }).count()) throw new Error("a viewer can clear a fee");
  });
}

await step(page, "app transactions: filters, a row opens the payment", async () => {
  const card = page.locator("[data-testid=app-transactions-card]");
  await card.getByRole("combobox", { name: "Status" }).waitFor();
  await card.getByRole("combobox", { name: "Currency" }).waitFor();
  await card.locator(".ant-table").waitFor();
  await sleep(1000);
  const row = card.locator(".ant-table-row").first();
  if (await row.count()) {
    await row.locator("td").nth(1).click();
    await page.getByText("Order reference").waitFor();
    await page.goBack();
  }
});

await step(page, "app withdrawals: list and the link to the queue", async () => {
  const card = page.locator("[data-testid=app-withdrawals-card]");
  await card.locator(".ant-table").waitFor();
  await card.getByRole("link", { name: "Open the withdrawals queue" }).click();
  await page.getByRole("heading", { name: "Withdrawals" }).waitFor();
  await page.getByRole("combobox", { name: "App" }).waitFor();
  if (!page.url().includes(`appId=${appId}`)) throw new Error(`queue not filtered by the app: ${page.url()}`);
});

await browser.close();
const failed = results.filter((r) => !r.ok).length;
console.log(`${results.length - failed} passed, ${failed} failed`);
process.exit(failed ? 1 : 0);
