"""Payments end to end, through the GATEWAY, with every real service (Kratos, registry, user, notification, partner-service,
payment-service).

Staff (a temporary SUPER_ADMIN): a LIVE app with capability pay.request, payment settings (USD + ETB, min/max), the partner's
public key, allowed server addresses and a callback URL; a partner (KYC VERIFIED) owning the app (skipped parts when
partner-service does not answer); an ETB bank. A real app user. The mini app backend (signed ADERA-SIG-1) creates payments; the
user opens one, checks out (a Stripe PaymentIntent) and pays with a test card; the app gets the signed payment.succeeded callback.
The ledger and the owner's summary show gross, the 5% fee (whatever the settings say), net, pending and availableAt; staff end the
holding period. Automatic payouts: the owner connects Stripe (Accounts v2); once Stripe has verified the account it is approved
by itself and the USD money waiting in the balance is transferred to it (a real Stripe TEST transfer from the payment's charge),
and a new USD payment is transferred the moment it succeeds. ETB with automatic payouts switched off: the owner withdraws by
request to a bank (mark-paid, rejections and cancellations return the money); switched back on, a new ETB payment becomes a
PENDING_MANUAL payout (placeholder local provider: staff pay by hand and mark it paid) and the payout job sweeps out what was left. The app's own fee: staff set 4.5% for the app (a new payment pays it, the owner's summary shows it), then clear it
(the next payment pays the general fee again, the earlier one keeps 4.5%). Refusals: wrong currency, over the maximum, a declined card (payment.failed callback). Everything made is removed again.

Card provider: whatever payment-service runs with. With the FAKE provider (no STRIPE_SECRET_KEY) the card is "entered" through
payment-service's /dev/fake-stripe endpoint. With Stripe TEST mode the PaymentIntent is confirmed through the Stripe API with
payment method pm_card_visa, using the TEST secret key from STRIPE_SECRET_KEY or deploy/local/payment-secrets.env (never printed;
a live key is refused). In TEST mode an Express account's onboarding cannot be completed by a script (Stripe refuses accepting its
terms of service by API), so a connected account filled with Stripe's test values (dashboard none) stands in for the finished
onboarding: its id is put on the partner's payout account with psql; everything after that is the real flow.

Needs DEV mode and PARTNER_ALLOW_PRIVATE_CALLBACKS=true (the callback receiver is on this machine).
Run from the repo root:  python3 -I tests/e2e/payments.py        (ADERA_PAYMENT_URL overrides http://127.0.0.1:8089)"""
import base64, hashlib, json, os, re, struct, subprocess, sys, tempfile, threading, time, urllib.error, urllib.parse, urllib.request, uuid, zlib
from http.server import BaseHTTPRequestHandler, HTTPServer

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import staff, tempstaff, userauth

G = staff.G; K = staff.K
P = os.environ.get("ADERA_PAYMENT_URL", "http://127.0.0.1:8089")
KRATOS_ADMIN = "http://127.0.0.1:4434"
MAILPIT = "http://127.0.0.1:8025"
ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
passed = failed = skipped = 0


def ok(label, cond, extra=""):
    global passed, failed
    passed, failed = (passed + 1, failed) if cond else (passed, failed + 1)
    print(("  PASS " if cond else "  FAIL ") + label + (f"  [{extra}]" if extra else ""))
    return cond


def skip(label, why):
    global skipped
    skipped += 1
    print(f"  SKIP {label}  ({why})")


def env_value(name, path=".env"):
    try:
        for line in open(os.path.join(ROOT, path)):
            if line.startswith(name + "="):
                return line.split("=", 1)[1].strip()
    except FileNotFoundError:
        pass
    return None


def psql(db, sql):
    r = subprocess.run(["docker", "compose", "exec", "-T", "postgres", "psql", "-U", "adera_admin", "-d", db, "-Atc", sql], capture_output=True, text=True, cwd=ROOT)
    if r.returncode != 0:
        print("  psql:", r.stderr.strip()[:200])
    return r.stdout.strip()


def raw(method, url, data=None, headers=None):
    try:
        r = urllib.request.urlopen(urllib.request.Request(url, data=data, method=method, headers=headers or {}), timeout=30)
        return r.status, r.read(), r.headers
    except urllib.error.HTTPError as e:
        return e.code, e.read(), e.headers


def png(w, h):
    rows = b"".join(b"\x00" + bytes([30, 120, 200]) * w for _ in range(h))
    def chunk(t, d): c = struct.pack(">I", len(d)) + t + d; return c + struct.pack(">I", zlib.crc32(t + d) & 0xffffffff)
    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 2, 0, 0, 0)) + chunk(b"IDAT", zlib.compress(rows)) + chunk(b"IEND", b"")


def logo_upload(app_id):
    b = "----adera" + uuid.uuid4().hex
    body = (f'--{b}\r\nContent-Disposition: form-data; name="file"; filename="logo.png"\r\nContent-Type: image/png\r\n\r\n').encode() + png(64, 64) + f"\r\n--{b}--\r\n".encode()
    return raw("POST", f"{G}/admin/api/v1/apps/{app_id}/logo", body, {**A, "Content-Type": f"multipart/form-data; boundary={b}"})[0]


# ---- the mini app backend: an RSA key pair made with openssl; only the public half is given to Adera ----------------------
tmp = tempfile.mkdtemp()
priv, pub = os.path.join(tmp, "partner.pem"), os.path.join(tmp, "partner.pub")
subprocess.run(["openssl", "genrsa", "-out", priv, "2048"], check=True, capture_output=True)
subprocess.run(["openssl", "rsa", "-in", priv, "-pubout", "-out", pub], check=True, capture_output=True)


def rs256(canonical):
    out = subprocess.run(["openssl", "dgst", "-sha256", "-sign", priv], input=canonical.encode(), capture_output=True, check=True).stdout
    return base64.b64encode(out).decode()


def signed(key_id, method, path, body=None):
    data = json.dumps(body).encode() if body is not None else b""
    ts = str(int(time.time()))
    canonical = f"ADERA-SIG-1\n{ts}\n{method}\n{path}\n{base64.b64encode(hashlib.sha256(data).digest()).decode()}"
    h = {"X-Adera-Key-Id": key_id, "X-Adera-Timestamp": ts, "X-Adera-Signature": rs256(canonical), "Content-Type": "application/json"}
    code, resp, hdrs = raw(method, G + path, data or None, h)
    try:
        return code, json.loads(resp or b"{}"), hdrs
    except Exception:
        return code, {"raw": resp[:100].decode(errors="replace")}, hdrs


# ---- the app's callback receiver -------------------------------------------------------------------------------------------
received = []


class Hook(BaseHTTPRequestHandler):
    def do_POST(self):
        body = self.rfile.read(int(self.headers.get("Content-Length", 0)))
        received.append((dict(self.headers), body))
        self.send_response(200); self.end_headers()

    def log_message(self, *a):
        pass


hook = HTTPServer(("0.0.0.0", 0), Hook)
threading.Thread(target=hook.serve_forever, daemon=True).start()


def host_ip():
    cid = subprocess.run(["docker", "compose", "ps", "-q", "notification-service"], capture_output=True, text=True, cwd=ROOT).stdout.strip()
    out = subprocess.run(["docker", "inspect", "-f", "{{range .NetworkSettings.Networks}}{{.Gateway}}{{end}}", cid], capture_output=True, text=True).stdout.strip()
    return out or "172.17.0.1"


hook_url = f"http://{host_ip()}:{hook.server_address[1]}/payments-hook"


def wait_callback(event, payment_id, tries=40):
    for _ in range(tries):
        for h, b in received:
            try:
                body = json.loads(b)
            except Exception:
                continue
            if body.get("event") == event and body.get("paymentId") == payment_id:
                return {k.lower(): v for k, v in h.items()}, body
        time.sleep(1)
    return None, None


# ---- the card provider -----------------------------------------------------------------------------------------------------
st, _, _ = raw("POST", P + "/dev/fake-stripe/payment-intents/pi_probe/confirm", b'{"paymentMethod":"pm_card_visa"}', {"Content-Type": "application/json"})
FAKE = st == 400  # the fake answers resource_missing for an unknown intent; with real Stripe the endpoint does not exist (404)
STRIPE_KEY = None
if not FAKE:
    STRIPE_KEY = os.environ.get("STRIPE_SECRET_KEY") or env_value("STRIPE_SECRET_KEY", "deploy/local/payment-secrets.env")
    if not STRIPE_KEY or not STRIPE_KEY.startswith("sk_test_"):
        raise SystemExit("payment-service uses Stripe, but no TEST secret key (sk_test_...) is available to confirm with: set STRIPE_SECRET_KEY "
                         "or deploy/local/payment-secrets.env. A live key is never used.")
print("card provider:", "FAKE (payment-service /dev/fake-stripe)" if FAKE else "Stripe TEST mode (confirm through the Stripe API)")


def stripe_api(method, path, form=None):
    data = urllib.parse.urlencode(form).encode() if form else None
    req = urllib.request.Request("https://api.stripe.com" + path, data=data, method=method, headers={"Authorization": "Bearer " + STRIPE_KEY})
    try:
        r = urllib.request.urlopen(req, timeout=30)
        return r.status, json.loads(r.read())
    except urllib.error.HTTPError as e:
        return e.code, json.loads(e.read() or b"{}")


def stripe_v2(method, path, body=None):
    """Accounts v2 (JSON, Stripe-Version 2026-11-18.endive), TEST key only."""
    data = json.dumps(body).encode() if body is not None else None
    h = {"Authorization": "Bearer " + STRIPE_KEY, "Stripe-Version": "2026-11-18.endive", "Content-Type": "application/json"}
    try:
        r = urllib.request.urlopen(urllib.request.Request("https://api.stripe.com" + path, data=data, method=method, headers=h), timeout=30)
        return r.status, json.loads(r.read())
    except urllib.error.HTTPError as e:
        return e.code, json.loads(e.read() or b"{}")


def pay_with(intent_id, card):
    """The user enters a card in the payment sheet. card: visa | declined."""
    if FAKE:
        pm = {"visa": "pm_card_visa", "declined": "4000000000000002"}[card]
        st, _, _ = raw("POST", f"{P}/dev/fake-stripe/payment-intents/{intent_id}/confirm", json.dumps({"paymentMethod": pm}).encode(),
                       {"Content-Type": "application/json"})
        return st
    pm = {"visa": "pm_card_visa", "declined": "pm_card_chargeDeclined"}[card]
    st, r = stripe_api("POST", f"/v1/payment_intents/{intent_id}/confirm", {"payment_method": pm})
    return st


# ---- sessions ----------------------------------------------------------------------------------------------------------------
def mails(email):
    st, r = staff.call("GET", f"{MAILPIT}/api/v1/search?query=" + urllib.parse.quote(f'to:"{email}"'))
    return r.get("messages", []) if st == 200 and isinstance(r, dict) else []


def partner_session(email):
    """Kratos emailed code (from Mailpit) + a new authenticator app -> aal2 token."""
    flow = userauth.init("login")
    seen = {m.get("ID") for m in mails(email)}
    userauth.submit("login", flow, {"method": "code", "identifier": email})
    code = None
    for _ in range(30):
        for m in mails(email):
            if m.get("ID") not in seen:
                hit = re.search(r"\b(\d{6})\b", (m.get("Subject") or "") + " " + (m.get("Snippet") or ""))
                if hit:
                    code = hit.group(1)
        if code:
            break
        time.sleep(1)
    if not code:
        raise SystemExit("no sign-in code for " + email)
    st, r = userauth.submit("login", flow, {"method": "code", "identifier": email, "code": code})
    token = r.get("session_token")
    secret = staff.enrol_totp(token)
    st, _ = staff.call("GET", G + "/partner/api/v1/me", headers={"Authorization": "Bearer " + token})
    if st == 200:
        return token
    staff.wait_for_next_window()
    return staff.upgrade_to_aal2(token, secret)


# after purging a test app's journals, the shared per-currency accounts (clearing, fees) must again equal their entries
RECOMPUTE_SYSTEM = ("UPDATE ledger_account a SET balance = COALESCE((SELECT SUM(CASE WHEN e.direction = a.normal_side THEN e.amount ELSE -e.amount END) "
                    "FROM ledger_entry e WHERE e.account_id = a.id), 0) WHERE a.app_id IS NULL")

handle = tempstaff.script_session("SUPER_ADMIN")
A = {"Authorization": "Bearer " + handle.token}
def admin(method, path, body=None): return staff.call(method, G + "/admin/api/v1" + path, body, A)


tag = uuid.uuid4().hex[:6]
slug = "e2e-pay-" + tag
app_id = partner_id = user_id = bank_id = None
etb_switched_off = False
extra_usd_fees = 0  # fees of USD payments made by the automatic payout checks
owner_token = None
stripe_accounts = []
try:
    print("setup (staff, through the gateway)")
    st, app = admin("POST", "/apps", {"slug": slug, "name": {"en": "E2E Pay"}, "supportEmail": "support@example.com"})
    ok("app created", st in (200, 201), st); app_id = app.get("id")
    st, _ = admin("PUT", f"/apps/{app_id}/capabilities/pay.request", {"state": "GRANTED", "purpose": {"en": "Take card payments for your orders."}})
    ok("capability pay.request granted", st == 200, st)
    st, r = admin("PUT", f"/apps/{app_id}/payment-settings", {"allowedCurrencies": ["USD", "ETB"], "minAmountMinor": 100, "maxAmountMinor": 1_000_000})
    ok("payment settings: USD and ETB, 1.00 to 10 000.00", st == 200, f"{st} {r}")
    ok("logo uploaded", logo_upload(app_id) == 200)
    st, _ = admin("POST", f"/apps/{app_id}/status", {"status": "LIVE"}); ok("app LIVE", st == 200, st)
    st, r = admin("POST", f"/apps/{app_id}/keys", {"environment": "DEV", "publicKeyPem": open(pub).read(), "label": "e2e payments"})
    ok("partner public key registered", st == 200, st); key_id = r.get("keyId")
    st, r = admin("PUT", f"/apps/{app_id}/environments/DEV", {"allowedCidrs": ["127.0.0.1", "172.16.0.0/12", "192.168.0.0/16", "10.0.0.0/8"],
                                                                "callbackUrl": hook_url})
    ok("server addresses and callback URL set", st == 200, f"{st} {r}")
    st, s = admin("GET", "/payment-settings")
    ok("payment settings readable (staff)", st == 200 and "feeBps" in s, st)
    fee_bps = {c: s["feeBps"].get(c, {}).get("card", 0) for c in ("USD", "ETB")}
    hold_days = s.get("holdDays")
    print(f"  (fees in bps {fee_bps}, holding {hold_days} days)")
    st, b = admin("POST", "/banks", {"code": "E2E" + tag.upper(), "name": {"en": "E2E Bank " + tag, "am": "ባንክ"},
                                     "accountNumberPattern": "^1000\\d{9}$", "accountNumberHint": "13 digits starting with 1000"})
    ok("an ETB bank on the staff list", st == 201, f"{st} {b}"); bank_id = b.get("id")

    print("a partner owning the app")
    owner_email = f"e2e-payowner-{tag}@adera.local"
    # a US company: Stripe offers connected accounts (stripe_transfers) in the US, not in ET
    st, p = admin("POST", "/partners", {"company": {"legalName": "E2E Pay PLC", "country": "US"}, "owner": {"name": "E2E Pay Owner", "email": owner_email}})
    if st == 404:
        skip("partner, portal money and withdrawals", "partner-service staff API answers 404")
    else:
        ok("partner created with its owner", st == 201, f"{st} {p}"); partner_id = p.get("id")
        st, _ = admin("PUT", f"/partners/{partner_id}/kyc", {"status": "VERIFIED", "note": "e2e"}); ok("KYC VERIFIED", st == 200, st)
        st, _ = admin("PUT", f"/partners/{partner_id}/apps/{app_id}"); ok("app linked to the partner", st == 200, st)
        owner_token = partner_session(owner_email)

    print("a real app user")
    user_token, user_id = userauth.signup_verified("tadesse", phone="+2519" + str(int(time.time()))[-8:])
    U = {"Authorization": "Bearer " + user_token}
    st, r = staff.call("POST", "http://127.0.0.1:8086/internal/aliases", {"appId": app_id, "userId": user_id}, {"X-Internal-Secret": env_value("INTERNAL_API_SECRET")})
    ok("the user's id for the app (alias) minted", st == 200 and r.get("alias", "").startswith("u_p_"), st); alias = r.get("alias")
    time.sleep(16)  # registry answers are cached for 15 s by notification-service and payment-service

    def new_payment(amount, currency, ref, **extra):
        body = {"amount": amount, "currency": currency, "userAlias": alias, "orderRef": ref, "description": {"en": "E2E order " + ref},
                "idempotencyKey": "idem-" + ref, **extra}
        return signed(key_id, "POST", "/v1/payments", body), body

    print("the mini app asks for money (signed)")
    (code, r, h), usd_body = new_payment(10_000, "USD", "usd-1-" + tag, metadata={"table": 7})
    ok("POST /v1/payments -> 201 CREATED", code == 201 and r.get("status") == "CREATED", f"{code} {r}")
    ok("the answer is signed by Adera", bool(h.get("X-Adera-Signature")) and bool(h.get("X-Adera-Key-Id")))
    usd_id = r.get("paymentId")
    code2, r2, _ = signed(key_id, "POST", "/v1/payments", usd_body)
    ok("same request again -> 200, same payment", code2 == 200 and r2.get("paymentId") == usd_id, f"{code2} {r2}")
    code2, r2, _ = signed(key_id, "POST", "/v1/payments", {**usd_body, "amount": 10_001})
    ok("same idempotencyKey, other body -> 409", code2 == 409 and r2.get("error") == "idempotency_key_reused", f"{code2} {r2}")
    (code2, r2, _), _ = new_payment(1_000_001, "USD", "big-" + tag)
    ok("over the app's maximum -> 400 amount_above_maximum", code2 == 400 and r2.get("error") == "amount_above_maximum", f"{code2} {r2}")
    (code2, r2, _), _ = new_payment(1_000, "EUR", "eur-" + tag)
    ok("a currency we do not support -> 400", code2 == 400 and "currency" in r2.get("fields", {}), f"{code2} {r2}")
    admin("PUT", f"/apps/{app_id}/payment-settings", {"allowedCurrencies": ["USD"]})
    time.sleep(16)
    (code2, r2, _), _ = new_payment(1_000, "ETB", "etb-refused-" + tag)
    ok("ETB while the app may only take USD -> 400 currency_not_allowed", code2 == 400 and r2.get("error") == "currency_not_allowed", f"{code2} {r2}")
    admin("PUT", f"/apps/{app_id}/payment-settings", {"allowedCurrencies": ["USD", "ETB"]})
    time.sleep(16)
    code2, r2, _ = signed(key_id, "GET", f"/v1/payments/{usd_id}")
    ok("GET /v1/payments/{id} (the app's view, no real user id)", code2 == 200 and r2.get("userAlias") == alias and user_id not in json.dumps(r2), f"{code2}")

    print("the user pays")
    st, v = staff.call("GET", f"{G}/api/v1/payments/{usd_id}", headers=U)
    ok("the super app shows the payment (app name, amount, card)", st == 200 and v.get("app", {}).get("name") == "E2E Pay" and v.get("amount") == 10_000
       and v.get("methods", [{}])[0].get("key") == "card", f"{st} {v}")
    st, c = staff.call("POST", f"{G}/api/v1/payments/{usd_id}/checkout", {"method": "card"}, U)
    ok("checkout -> a Stripe PaymentIntent in USD", st == 200 and c.get("provider") == "stripe" and "_secret_" in (c.get("clientSecret") or "")
       and c.get("currency") == "USD", f"{st} {c.get('paymentIntentId')}")
    intent = c.get("paymentIntentId")
    if not FAKE:
        sti, pi = stripe_api("GET", f"/v1/payment_intents/{intent}")
        ok("Stripe has the intent: 100.00 USD, our payment id in its metadata", sti == 200 and pi.get("amount") == 10_000 and pi.get("currency") == "usd"
           and pi.get("metadata", {}).get("paymentId") == usd_id, sti)
    ok("card accepted by the provider (" + ("fake" if FAKE else "pm_card_visa") + ")", pay_with(intent, "visa") == 200)
    st, cf = staff.call("POST", f"{G}/api/v1/payments/{usd_id}/confirm", None, U)
    ok("confirm -> SUCCEEDED (read back from Stripe)", st == 200 and cf.get("status") == "SUCCEEDED", f"{st} {cf}")
    hdrs, cb = wait_callback("payment.succeeded", usd_id)
    ok("the app received payment.succeeded, signed", cb is not None and cb.get("amount") == 10_000 and bool((hdrs or {}).get("x-adera-signature")), cb)
    expected_fee = (10_000 * fee_bps["USD"] + 5_000) // 10_000
    code2, r2, _ = signed(key_id, "GET", f"/v1/payments/{usd_id}")
    ok(f"fee {expected_fee} ({fee_bps['USD']} bps) and net {10_000 - expected_fee}", r2.get("fee") == expected_fee and r2.get("net") == 10_000 - expected_fee, r2)

    print("a declined card")
    (code, r, _), _ = new_payment(2_000, "USD", "usd-declined-" + tag)
    dec_id = r.get("paymentId")
    st, c = staff.call("POST", f"{G}/api/v1/payments/{dec_id}/checkout", {"method": "card"}, U)
    pay_with(c.get("paymentIntentId"), "declined")
    st, cf = staff.call("POST", f"{G}/api/v1/payments/{dec_id}/confirm", None, U)
    ok("declined card -> FAILED", st == 200 and cf.get("status") == "FAILED", f"{st} {cf}")
    _, cb = wait_callback("payment.failed", dec_id)
    ok("the app received payment.failed", cb is not None and cb.get("status") == "FAILED", cb)

    print("an ETB payment")
    (code, r, _), _ = new_payment(200_000, "ETB", "etb-1-" + tag)
    etb_id = r.get("paymentId")
    st, c = staff.call("POST", f"{G}/api/v1/payments/{etb_id}/checkout", {"method": "card"}, U)
    etb_ok = st == 200
    if etb_ok:
        pay_with(c.get("paymentIntentId"), "visa")
        st, cf = staff.call("POST", f"{G}/api/v1/payments/{etb_id}/confirm", None, U)
        etb_ok = cf.get("status") == "SUCCEEDED"
    ok("2000.00 ETB paid by card", etb_ok, f"{st} {c if st != 200 else cf}")

    print("ledger and balances")
    st, chk = admin("GET", "/money/ledger-check"); ok("ledger consistent (every journal balances)", st == 200 and chk.get("ok"), chk)
    st, d = admin("GET", f"/payments/{usd_id}")
    ok("staff payment detail with ledger lines", st == 200 and len(d.get("ledger", [])) == 3, f"{st} {len(d.get('ledger', []))}")
    if owner_token and usd_id:
        O = {"Authorization": "Bearer " + owner_token}
        st, sm = staff.call("GET", G + "/partner/api/v1/money/summary", headers=O)
        row = next((x for x in sm.get("apps", []) if x.get("appId") == app_id and x.get("currency") == "USD"), {}) if st == 200 else {}
        ok("owner's summary: USD pending = net, fees, gross", row.get("pending") == 10_000 - expected_fee and row.get("lifetimeFees") == expected_fee
           and row.get("lifetimeGross") == 10_000 and row.get("available") == 0, f"{st} {row}")
        st, tx = staff.call("GET", G + f"/partner/api/v1/money/transactions/{usd_id}", headers=O)
        if st == 200 and tx.get("paidAt") and tx.get("availableAt"):
            from datetime import datetime
            held = (datetime.fromisoformat(tx["availableAt"].replace("Z", "+00:00")) - datetime.fromisoformat(tx["paidAt"].replace("Z", "+00:00"))).days
        else:
            held = None
        ok(f"availableAt = paidAt + {hold_days} days", held == hold_days, f"{st} {held}")
        st, csv_body, _ = raw("GET", G + f"/partner/api/v1/money/transactions.csv?appId={app_id}", None, O)
        ok("transactions CSV", st == 200 and csv_body.startswith(b"paymentId,") and usd_id.encode() in csv_body, st)

        print("the holding period ends (staff, dev only)")
        for pid in (usd_id, etb_id):
            st, r = admin("POST", f"/payments/{pid}/release-now")
            ok(f"release-now {pid[:8]}", st == 200 and r.get("releasedAt"), f"{st} {r.get('error')}")
        st, sm = staff.call("GET", G + "/partner/api/v1/money/summary", headers=O)
        usd = next((x for x in sm.get("apps", []) if x.get("appId") == app_id and x.get("currency") == "USD"), {})
        ok("USD now available", usd.get("available") == 10_000 - expected_fee and usd.get("pending") == 0, usd)

        print("USD: automatic payout to the partner's Stripe account")
        st, s = staff.call("POST", G + "/partner/api/v1/money/payout-accounts/stripe", {"currency": "USD"}, O)
        connect_off = st == 502 and s.get("providerCode") == "connect_not_enabled"
        if connect_off:
            skip("Stripe connected account and automatic USD payouts", "the Stripe account has not activated Connect (dashboard.stripe.com/connect)")
        else:
            ok("Stripe connected account (Accounts v2) + onboarding link", st == 201 and s.get("onboardingUrl"), f"{st} {s}")
        acct = (s.get("payoutAccount") or {})
        if acct.get("stripe", {}).get("accountId"):
            stripe_accounts.append(acct["stripe"]["accountId"])
        usd_net = 10_000 - expected_fee
        if not connect_off and not FAKE:
            ok("the link is Stripe's hosted onboarding", (s.get("onboardingUrl") or "").startswith("https://connect.stripe.com/"), s.get("onboardingUrl", "")[:40])
            sta, a2 = stripe_v2("GET", f"/v2/core/accounts/{acct.get('stripe', {}).get('accountId')}?include=configuration.recipient")
            ok("Stripe has it: Express dashboard, recipient configuration asking for stripe_transfers", sta == 200 and a2.get("dashboard") == "express"
               and "recipient" in (a2.get("applied_configurations") or []), f"{sta} {a2.get('dashboard')} {a2.get('applied_configurations')}")
            st, rf = staff.call("GET", G + f"/partner/api/v1/money/payout-accounts/{acct.get('id')}/refresh", headers=O)
            ok("onboarding not finished yet -> NEEDS_STRIPE_ONBOARDING, transfers not active", rf.get("status") == "NEEDS_STRIPE_ONBOARDING"
               and not rf.get("stripe", {}).get("transfersActive"), f"{rf.get('status')} {rf.get('stripe')}")
            # An Express account's onboarding (Stripe's terms of service) can only be completed by a person on Stripe's pages: Stripe
            # refuses tos acceptance by API when it collects the requirements. So, TEST mode only, a connected account that Adera
            # fills with Stripe's test values (dashboard none: requirements collected by the platform) stands in for the partner's
            # finished onboarding: its id is put on the partner's payout account, everything after that is the real flow.
            sta, test_acct = stripe_v2("POST", "/v2/core/accounts", {
                "contact_email": owner_email, "display_name": "E2E Pay PLC (test stand-in)", "dashboard": "none",
                "identity": {"country": "us", "entity_type": "individual", "individual": {"given_name": "Jenny", "surname": "Rosen", "email": owner_email},
                             "attestations": {"terms_of_service": {"account": {"date": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()), "ip": "8.8.8.8"}}}},
                "defaults": {"profile": {"business_url": "https://accessible.stripe.com"},
                             "responsibilities": {"fees_collector": "application", "losses_collector": "application"}},
                "configuration": {"recipient": {"capabilities": {"stripe_balance": {"stripe_transfers": {"requested": True}}}}},
                "include": ["configuration.recipient"]})
            transfers_status = (((test_acct.get("configuration") or {}).get("recipient") or {}).get("capabilities") or {}).get("stripe_balance", {}).get("stripe_transfers", {}).get("status")
            ok("TEST stand-in account: stripe_transfers active at once", sta == 200 and transfers_status == "active", f"{sta} {transfers_status} {test_acct.get('error')}")
            if test_acct.get("id"):
                stripe_accounts.append(test_acct["id"])
                psql("payments", f"UPDATE payout_account SET stripe_account_id = '{test_acct['id']}' WHERE id = '{acct.get('id')}'")
        if not connect_off and acct.get("id"):
            # the partner comes back from Stripe: the account is read again; transfers active -> approved, no staff step; the sweep pays
            st, rf = staff.call("GET", G + f"/partner/api/v1/money/payout-accounts/{acct.get('id')}/refresh", headers=O)
            ok("Stripe verified -> APPROVED by itself, default, usable now", rf.get("status") == "APPROVED" and rf.get("isDefault") and rf.get("usableNow")
               and rf.get("stripe", {}).get("transfersActive"), f"{rf.get('status')} {rf.get('stripe')}")
            st, a = admin("POST", f"/payout-accounts/{acct.get('id')}/approve", {})
            ok("staff approval is not needed (409)", st == 409, st)
            st, tx = staff.call("GET", G + f"/partner/api/v1/money/transactions/{usd_id}", headers=O)
            pay = tx.get("payout") or {}
            ok("the USD money waiting in the balance was swept out: payout PAID, transferred to Stripe", st == 200 and tx.get("payoutStatus") == "PAID"
               and pay.get("transferred") and (pay.get("reference") or "").startswith("tr_") and pay.get("amount") == usd_net, f"{st} {tx.get('payoutStatus')} {pay}")
            if not FAKE and (pay.get("reference") or "").startswith("tr_"):
                stt, tr = stripe_api("GET", f"/v1/transfers/{pay['reference']}")
                sti, pi = stripe_api("GET", f"/v1/payment_intents/{intent}")
                ok("Stripe has the transfer: the net, to the partner's account, from the payment's charge, grouped by the payment", stt == 200
                   and tr.get("amount") == usd_net and tr.get("currency") == "usd" and tr.get("destination") == test_acct.get("id")
                   and tr.get("source_transaction") == pi.get("latest_charge") and tr.get("transfer_group") == usd_id, f"{stt} {tr.get('amount')} {tr.get('destination')} {tr.get('source_transaction')}")
            st, sm = staff.call("GET", G + "/partner/api/v1/money/summary", headers=O)
            usd = next((x for x in sm.get("apps", []) if x.get("appId") == app_id and x.get("currency") == "USD"), {})
            ok("USD balance empty, all paid out", usd.get("available") == 0 and usd.get("pending") == 0 and usd.get("reserved") == 0
               and usd.get("lifetimePaidOut") == usd_net and sm.get("autoPayout", {}).get("USD") is True, usd)
            st, wl = admin("GET", f"/withdrawals?kind=AUTO&appId={app_id}&currency=USD")
            row = next((x for x in wl.get("items", []) if x.get("paymentId") == usd_id), {})
            ok("the staff payouts queue shows it: AUTO, stripe, the transfer id", st == 200 and row.get("kind") == "AUTO" and row.get("provider") == "stripe"
               and row.get("status") == "PAID" and row.get("reference") == pay.get("reference"), f"{st} {row}")
            st, d = admin("GET", f"/payments/{usd_id}")
            ok("staff payment detail: the payout journals are in its ledger lines", st == 200 and any(l.get("journal") == "WITHDRAWAL_PAID" for l in d.get("ledger", [])), st)
            print("  a new USD payment is transferred the moment it succeeds")
            (code, r, _), _ = new_payment(5_000, "USD", "usd-2-" + tag)
            usd2 = r.get("paymentId")
            st, c = staff.call("POST", f"{G}/api/v1/payments/{usd2}/checkout", {"method": "card"}, U)
            pay_with(c.get("paymentIntentId"), "visa")
            st, cf = staff.call("POST", f"{G}/api/v1/payments/{usd2}/confirm", None, U)
            extra_usd_fees += (5_000 * fee_bps["USD"] + 5_000) // 10_000
            st, tx2 = staff.call("GET", G + f"/partner/api/v1/money/transactions/{usd2}", headers=O)
            ok("confirm -> SUCCEEDED and already transferred to Stripe", cf.get("status") == "SUCCEEDED" and tx2.get("payoutStatus") == "PAID"
               and (tx2.get("payout") or {}).get("transferred"), f"{cf.get('status')} {tx2.get('payoutStatus')} {tx2.get('payout')}")

        print("ETB: with automatic payouts switched off, the money stays and partners withdraw by request (the fallback)")
        st, sw = admin("PUT", "/payment-settings", {"autoPayout": {"ETB": False}})
        ok("staff switch ETB automatic payouts off", st == 200 and sw.get("autoPayout", {}).get("ETB") is False and sw.get("autoPayout", {}).get("USD") is True, f"{st} {sw.get('autoPayout')}")
        etb_switched_off = True
        st, bad = staff.call("POST", G + "/partner/api/v1/money/payout-accounts/bank", {"currency": "ETB", "bankId": bank_id, "accountNumber": "2000123456789",
                                                                                       "accountHolder": "E2E Pay PLC"}, O)
        ok("account number not matching the bank's pattern -> 400", st == 400 and "accountNumber" in bad.get("fields", {}), st)
        st, ba = staff.call("POST", G + "/partner/api/v1/money/payout-accounts/bank", {"currency": "ETB", "bankId": bank_id, "accountNumber": "1000123456789",
                                                                                      "accountHolder": "E2E Pay PLC"}, O)
        ok("bank account added (masked)", st == 201 and ba.get("accountMasked") == "****6789", f"{st} {ba}")
        st, _ = admin("POST", f"/payout-accounts/{ba.get('id')}/approve", {}); ok("staff approve the bank account", st == 200, st)
        req = {"appId": app_id, "currency": "ETB", "amount": 50_000, "payoutAccountId": ba.get("id")}
        st, w1 = staff.call("POST", G + "/partner/api/v1/money/withdrawals", req, O)
        ok("owner requests 500.00 ETB", st == 201, f"{st} {w1}")
        st, a1 = admin("POST", f"/withdrawals/{w1.get('id')}/approve", {"note": "e2e"})
        ok("staff approve -> APPROVED (paid by hand)", st == 200 and a1.get("status") == "APPROVED" and a1.get("payoutAccount", {}).get("accountNumber") == "1000123456789", f"{st} {a1.get('status')}")
        st, m1 = admin("POST", f"/withdrawals/{w1.get('id')}/mark-paid", {"reference": "FT-E2E-" + tag})
        ok("staff mark paid -> PAID with the bank reference", st == 200 and m1.get("status") == "PAID", f"{st} {m1}")
        st, w2 = staff.call("POST", G + "/partner/api/v1/money/withdrawals", req, O)
        st, r2 = admin("POST", f"/withdrawals/{w2.get('id')}/reject", {"reason": "e2e: wrong account holder"})
        ok("staff reject -> REJECTED", st == 200 and r2.get("status") == "REJECTED", st)
        st, w3 = staff.call("POST", G + "/partner/api/v1/money/withdrawals", req, O)
        st, c3 = staff.call("POST", G + f"/partner/api/v1/money/withdrawals/{w3.get('id')}/cancel", None, O)
        ok("owner cancels -> CANCELLED", st == 200 and c3.get("status") == "CANCELLED", st)
        etb_net = 200_000 - (200_000 * fee_bps["ETB"] + 5_000) // 10_000
        st, sm = staff.call("GET", G + "/partner/api/v1/money/summary", headers=O)
        etb = next((x for x in sm.get("apps", []) if x.get("appId") == app_id and x.get("currency") == "ETB"), {})
        ok("rejected and cancelled money is available again", etb.get("available") == etb_net - 50_000 and etb.get("reserved") == 0
           and etb.get("lifetimePaidOut") == 50_000, etb)
        st, over = staff.call("POST", G + "/partner/api/v1/money/withdrawals", {**req, "amount": etb_net}, O)
        ok("more than available -> 409 insufficient_funds", st == 409 and over.get("error") == "insufficient_funds", f"{st} {over}")
        st, chk = admin("GET", "/money/ledger-check"); ok("ledger still consistent", chk.get("ok"), chk)

        print("ETB: automatic payouts back on -> the local provider placeholder (staff pay by hand)")
        st, sw = admin("PUT", "/payment-settings", {"autoPayout": {"ETB": True}})
        ok("staff switch ETB automatic payouts on", st == 200 and sw.get("autoPayout", {}).get("ETB") is True, st)
        etb_switched_off = False
        (code, r, _), _ = new_payment(100_000, "ETB", "etb-2-" + tag)
        etb2 = r.get("paymentId")
        st, c = staff.call("POST", f"{G}/api/v1/payments/{etb2}/checkout", {"method": "card"}, U)
        pay_with(c.get("paymentIntentId"), "visa")
        staff.call("POST", f"{G}/api/v1/payments/{etb2}/confirm", None, U)
        etb2_net = 100_000 - (100_000 * fee_bps["ETB"] + 5_000) // 10_000
        st, wl = admin("GET", f"/withdrawals?kind=AUTO&appId={app_id}&currency=ETB&status=PENDING_MANUAL")
        auto_etb = next((x for x in wl.get("items", []) if x.get("paymentId") == etb2), {})
        ok("a new ETB payment -> automatic payout PENDING_MANUAL (placeholder provider), to the approved bank account", auto_etb.get("provider") == "placeholder"
           and auto_etb.get("amount") == etb2_net and auto_etb.get("payoutAccount", {}).get("accountNumber") == "1000123456789", f"{st} {auto_etb}")
        st, m2 = admin("POST", f"/withdrawals/{auto_etb.get('id')}/mark-paid", {"reference": "FT-AUTO-" + tag})
        ok("staff pay it by hand and mark it paid", st == 200 and m2.get("status") == "PAID", f"{st} {m2}")
        st, tx = staff.call("GET", G + f"/partner/api/v1/money/transactions/{etb2}", headers=O)
        ok("the partner sees it paid, with the bank reference", tx.get("payoutStatus") == "PAID" and (tx.get("payout") or {}).get("reference") == "FT-AUTO-" + tag, tx.get("payout"))
        # what was left of the first ETB payment (after the manual withdrawal) is swept by the payout job (every minute)
        left = etb_net - 50_000
        swept = {}
        for _ in range(100):
            st, wl = admin("GET", f"/withdrawals?kind=AUTO&appId={app_id}&currency=ETB")
            swept = next((x for x in wl.get("items", []) if x.get("paymentId") == etb_id), {})
            if swept:
                break
            time.sleep(1)
        ok(f"the job swept the rest of the first ETB payment out ({left / 100:.2f} ETB, not more than is left)", swept.get("amount") == left
           and swept.get("status") == "PENDING_MANUAL", swept or "nothing within 100 s")
        if swept.get("id"):
            st, rj = admin("POST", f"/withdrawals/{swept['id']}/reject", {"reason": "e2e: staff could not pay this one"})
            ok("staff reject an automatic payout -> the money is back in the balance", st == 200 and rj.get("status") == "REJECTED", st)
        st, chk = admin("GET", "/money/ledger-check"); ok("ledger consistent after the automatic payouts", chk.get("ok"), chk)

    print("the app's own fee (staff), over the general fee")
    def paid(amount, currency, ref):
        (code, r, _), _ = new_payment(amount, currency, ref)
        pid = r.get("paymentId")
        st, c = staff.call("POST", f"{G}/api/v1/payments/{pid}/checkout", {"method": "card"}, U)
        if st == 200:
            pay_with(c.get("paymentIntentId"), "visa")
            staff.call("POST", f"{G}/api/v1/payments/{pid}/confirm", None, U)
        return pid
    st, own = admin("PUT", f"/money/apps/{app_id}/fees", {"feeBps": {"USD": {"card": 450}}})
    ok("staff set 4.5% for this app (USD card)", st == 200 and own.get("fees", {}).get("effective", {}).get("USD", {}).get("card") == 450
       and own.get("fees", {}).get("general", {}).get("USD", {}).get("card") == fee_bps["USD"], f"{st} {own}")
    st, bad = admin("PUT", f"/money/apps/{app_id}/fees", {"feeBps": {"USD": {"card": 5001}}})
    ok("more than 50% -> 400", st == 400 and "feeBps" in bad.get("fields", {}), f"{st} {bad}")
    st, lst = admin("GET", "/money/app-fees")
    ok("the app is on the list of apps with their own fee", st == 200 and any(i.get("appId") == app_id and i.get("feeBps") == 450 for i in lst.get("items", [])), st)
    own_id = paid(10_000, "USD", "usd-own-fee-" + tag)
    st, d = admin("GET", f"/payments/{own_id}")
    ok("a new payment pays 4.5%: fee 450, net 9550", st == 200 and d.get("feeBps") == 450 and d.get("fee") == 450 and d.get("net") == 9_550, f"{st} {d.get('status')} {d.get('feeBps')} {d.get('fee')}")
    if owner_token:
        st, sm = staff.call("GET", G + "/partner/api/v1/money/summary", headers={"Authorization": "Bearer " + owner_token})
        usd = next((x for x in sm.get("apps", []) if x.get("appId") == app_id and x.get("currency") == "USD"), {}) if st == 200 else {}
        ok("the owner's summary shows the app's fee: 4.5% (USD)", st == 200 and sm.get("fees", {}).get(app_id, {}).get("USD", {}).get("card") == 450
           and usd.get("feeBps") == 450, f"{st} {sm.get('fees', {}).get(app_id)} {usd.get('feeBps')}")
    st, money = admin("GET", f"/money/apps/{app_id}")
    usd_b = next((b for b in money.get("balances", []) if b.get("currency") == "USD"), {}) if st == 200 else {}
    ok("staff app money: balances, fees and counts", st == 200 and money.get("counts", {}).get("payments", 0) >= 4 and usd_b.get("lifetimeFees") == expected_fee + extra_usd_fees + 450,
       f"{st} {money.get('counts')} {usd_b}")
    st, pl = admin("GET", f"/payments?appId={app_id}&status=SUCCEEDED&currency=USD")
    ok("staff payments filtered by the app", st == 200 and {own_id, usd_id} <= {x.get("paymentId") for x in pl.get("items", [])}
       and all(x.get("appId") == app_id for x in pl.get("items", [])), st)
    st, wl = admin("GET", f"/withdrawals?appId={app_id}")
    ok("staff withdrawals filtered by the app", st == 200 and all(x.get("appId") == app_id for x in wl.get("items", [])), st)
    st, cl = admin("DELETE", f"/money/apps/{app_id}/fees/USD/card")
    ok("staff clear it: back to the general fee", st == 200 and not cl.get("fees", {}).get("overrides") and cl.get("fees", {}).get("effective", {}).get("USD", {}).get("card") == fee_bps["USD"],
       f"{st} {cl.get('fees')}")
    gen_id = paid(10_000, "USD", "usd-general-fee-" + tag)
    st, d = admin("GET", f"/payments/{gen_id}")
    gen_fee = (10_000 * fee_bps["USD"] + 5_000) // 10_000
    ok(f"the next payment pays the general {fee_bps['USD'] / 100:g}%: fee {gen_fee}", st == 200 and d.get("feeBps") == fee_bps["USD"] and d.get("fee") == gen_fee, f"{st} {d.get('feeBps')} {d.get('fee')}")
    st, d = admin("GET", f"/payments/{own_id}")
    ok("the earlier payment keeps its 4.5%", d.get("fee") == 450, d.get("fee"))
    st, chk = admin("GET", "/money/ledger-check"); ok("ledger consistent after the fee change", chk.get("ok"), chk)
finally:
    print("cleanup")
    if etb_switched_off:
        admin("PUT", "/payment-settings", {"autoPayout": {"ETB": True}})
    if app_id:
        targets = psql("payments", f"SELECT id FROM payment WHERE app_id = '{app_id}' UNION ALL SELECT id FROM withdrawal WHERE app_id = '{app_id}'").splitlines()
        psql("payments", f"DELETE FROM callback_outbox WHERE app_id = '{app_id}'")
        psql("payments", "SET adera.ledger_purge = 'on'; "
                         f"DELETE FROM ledger_entry WHERE journal_id IN (SELECT id FROM ledger_journal WHERE app_id = '{app_id}'); "
                         f"DELETE FROM ledger_journal WHERE app_id = '{app_id}'; DELETE FROM ledger_account WHERE app_id = '{app_id}'; " + RECOMPUTE_SYSTEM)
        psql("payments", f"DELETE FROM withdrawal WHERE app_id = '{app_id}'")
        psql("payments", f"DELETE FROM payment WHERE app_id = '{app_id}'")
        psql("payments", f"DELETE FROM app_fee WHERE app_id = '{app_id}'")
        psql("notification", f"DELETE FROM callback WHERE app_id = '{app_id}'")
        if targets:
            psql("registry", "DELETE FROM audit_event WHERE target_id IN (" + ",".join("'" + t + "'" for t in targets) + ")")
    if partner_id:
        accts = psql("payments", f"SELECT id FROM payout_account WHERE partner_id = '{partner_id}'").splitlines()
        psql("payments", f"DELETE FROM payout_account WHERE partner_id = '{partner_id}'")
        if accts:
            psql("registry", "DELETE FROM audit_event WHERE target_id IN (" + ",".join("'" + t + "'" for t in accts) + ")")
        for ident in psql("partners", f"SELECT identity_id FROM partner_member WHERE partner_id = '{partner_id}'").splitlines():
            staff.call("DELETE", f"{KRATOS_ADMIN}/admin/identities/{ident}")
        psql("partners", f"DELETE FROM partner WHERE id = '{partner_id}'")
        psql("registry", f"DELETE FROM audit_event WHERE target_id = '{partner_id}'")
    if bank_id:
        psql("payments", f"DELETE FROM bank WHERE id = '{bank_id}'")
        psql("registry", f"DELETE FROM audit_event WHERE target_id = '{bank_id}'")
    if STRIPE_KEY:
        for a in stripe_accounts:  # test-mode connected accounts made by this run
            stripe_api("DELETE", f"/v1/accounts/{a}")
    if app_id:
        psql("registry", f"DELETE FROM mini_app WHERE id = '{app_id}'")
        psql("registry", f"DELETE FROM audit_event WHERE target_id = '{app_id}'")
    if user_id:
        staff.call("DELETE", f"{KRATOS_ADMIN}/admin/identities/{user_id}")
        for t in ("app_user_alias", "device", "consent_event", "app_consent"):
            psql("users", f"DELETE FROM {t} WHERE user_id='{user_id}'")
        psql("users", f"DELETE FROM app_user WHERE id='{user_id}'")
    handle.close()
print(f"\n{passed} passed, {failed} failed, {skipped} skipped")
sys.exit(1 if failed else 0)
