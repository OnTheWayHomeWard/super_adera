// Browser check (Playwright): the Activities tab, the global switch and the activity reports queue. Run with:
//   SCRIPT=activities.mjs ROLE=ADMIN bash tests/ui/run.sh      (also try ROLE=VIEWER and ROLE=SUPER_ADMIN)
// Needs the registry-service and user-service activity endpoints. It kills and unkills the first app's activities (ADMIN and up).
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
  const file = `activities-${ROLE.toLowerCase()}-${String(results.length + 1).padStart(2, "0")}-${name.replace(/[^a-z0-9]+/gi, "-").toLowerCase()}`;
  try {
    await fn();
    await page.screenshot({ path: `${OUT}/${file}.png`, fullPage: true });
    results.push({ name, ok: true });
    console.log(`  ok  ${name}`);
  } catch (e) {
    await page.screenshot({ path: `${OUT}/FAIL-${file}.png`, fullPage: true }).catch(() => undefined);
    results.push({ name, ok: false });
    console.log(`FAIL  ${name}: ${String(e).split("\n")[0]}`);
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

await step(page, "Activities tab: state, approved types and dropped cards", async () => {
  await page.goto(`${BASE}/apps`);
  await page.getByRole("heading", { name: "Mini apps" }).waitFor();
  const href = await page.locator('a[href*="/apps/"]').filter({ hasNotText: /New app/ }).first().getAttribute("href");
  const id = /\/apps\/([0-9a-f-]{36})/.exec(href ?? "")?.[1];
  if (!id) throw new Error(`no app link found (${href})`);
  await page.goto(`${BASE}/apps/${id}?tab=activities`);
  await page.getByText("Approved card types").waitFor();
  for (const t of ["info", "yes_no", "choice", "dropdown", "multi_choice", "rating", "text", "status"]) await page.getByRole("checkbox", { name: new RegExp(`^${t} `) }).waitFor();
  await page.getByText("Dropped cards (last 7 days)").waitFor();
  await page.getByText(/Activities are off|Users who allowed it|Staff stopped this app/).first().waitFor();
});

if (writer) {
  await step(page, "settings: a bad feed URL is refused next to the field, then saved", async () => {
    await page.getByLabel("Feed URL").fill("http://partner.example/feed");
    await page.getByRole("button", { name: "Save activity settings" }).click();
    await page.getByText("Must start with https://").first().waitFor();
    await page.getByLabel("Feed URL").fill("https://partner.example/adera/activities");
    await page.getByLabel("Answer URL").fill("https://partner.example/adera/activities/answer");
    await page.getByRole("checkbox", { name: /^yes_no / }).check();
    await page.getByRole("button", { name: "Save activity settings" }).click();
    await page.getByText("Saved", { exact: true }).waitFor();
  });

  await step(page, "kill needs a reason, shows KILLED, then unkill", async () => {
    await page.getByRole("button", { name: "Kill activities" }).click();
    const dialog = page.getByRole("dialog");
    const ok = dialog.getByRole("button", { name: "Kill activities" });
    if (!(await ok.isDisabled())) throw new Error("kill allowed without a reason");
    await dialog.getByRole("textbox").fill("ui test");
    await ok.click();
    await page.getByText("Staff stopped this app's activities").waitFor();
    await page.getByText("Reason: ui test").waitFor();
    await page.getByRole("button", { name: "Unkill activities" }).click();
    await page.getByRole("dialog").getByRole("textbox").fill("ui test over");
    await page.getByRole("dialog").getByRole("button", { name: "Unkill" }).click();
    await page.getByRole("button", { name: "Kill activities" }).waitFor();
  });
} else {
  await step(page, "viewer sees the settings but cannot save or kill", async () => {
    await page.getByText("Your role can view these settings but not change them.").waitFor();
    if (await page.getByRole("button", { name: "Save activity settings" }).count()) throw new Error("viewer has a Save button");
    if (await page.getByRole("button", { name: /Kill activities|Unkill activities/ }).count()) throw new Error("viewer has a kill button");
  });
}

await step(page, "Activities page: global switch", async () => {
  await page.getByRole("link", { name: "Activities", exact: true }).first().click();
  await page.getByText(/Activities run normally|Activities are stopped for every app/).waitFor();
  if (ROLE === "SUPER_ADMIN") {
    // open the dialog only: stopping every app's activities would disturb other tests
    await page.getByRole("button", { name: /Stop all activities|Turn all activities back on/ }).click();
    await page.getByRole("dialog").waitFor();
    await page.getByRole("dialog").getByRole("button", { name: "Cancel" }).click();
  } else {
    await page.getByText("Only a super admin can change this.").waitFor();
  }
});

await step(page, "Reported cards on the same page: status filter, a report shows its card and JSON", async () => {
  await page.getByRole("heading", { name: "Reported cards" }).waitFor();
  await page.getByText("All", { exact: true }).click();
  const report = page.getByTestId("activity-report").first();
  await report.or(page.getByText("No reports match these filters.")).first().waitFor();
  if (await page.getByTestId("activity-report").count()) {
    await report.getByLabel("The reported card").waitFor();
    await report.getByRole("button", { name: "Show the card's JSON" }).click();
    await report.locator("pre").waitFor();
  }
  await page.screenshot({ path: OUT + "/activities-page.png", fullPage: true });
  // the old address still works
  await page.goto(page.url().replace(/\/activities.*$/, "/activity-reports"));
  await page.getByRole("heading", { name: "Reported cards" }).waitFor();
});

await browser.close();
const failed = results.filter((r) => !r.ok).length;
console.log(`${results.length - failed} passed, ${failed} failed`);
process.exit(failed ? 1 : 0);
