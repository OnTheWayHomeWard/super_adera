"""Activities (docs section 17) end to end, through the GATEWAY, with every real service (Kratos, registry, user, notification).

This script plays both other parties: the PARTNER (a tiny HTTP server on 127.0.0.1 with a feed and an answer endpoint that checks
each activity ticket offline, with the public key from /.well-known/jwks.json) and the PHONE (it asks Adera for the activity sources
and then calls the partner directly, as the super app does: Adera never calls the feed).

Steps: a temporary SUPER_ADMIN creates a LIVE app, grants activity.post and sets the activity settings (feed/answer URLs on the local
server); a new user signs up, opens the app (launch: creates the pseudonymous id), allows activity.post; activity-sources lists the app
with a ticket (RS256, kid from the JWKS; aud, sub, scope, lim, exp checked); the feed and the answer accept the ticket; If-None-Match
gives 304; kill -> removed and no ticket; unkill; global kill; a type change reaches lim.types; consent withdrawn -> removed; a report
and dropped-card counts, and the staff side of both. Settings changes are picked up within ~15 s (user-service caches registry's
settings), so the script polls. Cleans up everything it made, also when it fails (and always switches the global kill off again).

Needs the DEV stack (one-time codes from notification-service's dev endpoint). Runs the same way on the laptop and on the staging
server (from /opt/adera, where `docker compose` already uses both compose files).
Run from the repo root:  python3 -I tests/e2e/activities.py"""
import base64, json, os, struct, subprocess, sys, tempfile, threading, time, urllib.error, urllib.request, uuid, zlib
from datetime import datetime, timedelta, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import staff, tempstaff, userauth

G = staff.G
ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
KRATOS_ADMIN = "http://127.0.0.1:4434"
CACHE_WAIT = 30  # user-service reuses registry's activity settings for 15 s; poll up to twice that
passed = failed = 0


def ok(label, cond, extra=""):
    global passed, failed
    passed, failed = (passed + 1, failed) if cond else (passed, failed + 1)
    print(("  PASS " if cond else "  FAIL ") + label + (f"  [{extra}]" if extra != "" else ""))
    return cond


def psql(db, sql):
    return subprocess.run(["docker", "compose", "exec", "-T", "postgres", "psql", "-U", "adera_admin", "-d", db, "-Atc", sql],
                          capture_output=True, text=True, cwd=ROOT).stdout.strip()


def raw(method, url, data=None, headers=None):
    try:
        r = urllib.request.urlopen(urllib.request.Request(url, data=data, method=method, headers=headers or {}), timeout=30)
        return r.status, r.read(), r.headers
    except urllib.error.HTTPError as e:
        return e.code, e.read(), e.headers


def png(w, h):
    rows = b"".join(b"\x00" + bytes([200, 120, 30]) * w for _ in range(h))
    def chunk(t, d): c = struct.pack(">I", len(d)) + t + d; return c + struct.pack(">I", zlib.crc32(t + d) & 0xffffffff)
    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 2, 0, 0, 0)) + chunk(b"IDAT", zlib.compress(rows)) + chunk(b"IEND", b"")


def multipart(content):
    b = "----adera" + uuid.uuid4().hex
    body = (f'--{b}\r\nContent-Disposition: form-data; name="file"; filename="logo.png"\r\nContent-Type: image/png\r\n\r\n').encode() + content + f"\r\n--{b}--\r\n".encode()
    return body, f"multipart/form-data; boundary={b}"


# ---- the partner's ticket check: exactly what a mini app does (signature with the JWKS key named by kid, iss, aud, scope, exp) ----

def b64d(x):
    return base64.urlsafe_b64decode(x + "=" * (-len(x) % 4))


_jwks = {}


def jwks_key(kid):
    if kid not in _jwks:  # cache, refresh on an unknown kid
        for k in json.load(urllib.request.urlopen(G + "/.well-known/jwks.json"))["keys"]:
            _jwks[k["kid"]] = k
    return _jwks.get(kid)


def rs256_ok(token, jwk):
    """RS256 with the JWKS key (openssl builds the check from n and e)."""
    h, c, s = token.split(".")
    def der_len(n): return bytes([n]) if n < 128 else (b"\x81" + bytes([n]) if n < 256 else b"\x82" + n.to_bytes(2, "big"))
    def der(t, b): return bytes([t]) + der_len(len(b)) + b
    def di(b): b = b.lstrip(b"\x00"); b = (b"\x00" + b) if b[0] & 0x80 else b; return der(2, b)
    spki = der(0x30, der(0x30, bytes.fromhex("06092a864886f70d0101010500")) + der(3, b"\x00" + der(0x30, di(b64d(jwk["n"])) + di(b64d(jwk["e"])))))
    pem = "-----BEGIN PUBLIC KEY-----\n" + base64.encodebytes(spki).decode() + "-----END PUBLIC KEY-----\n"
    with tempfile.TemporaryDirectory() as t:
        open(t + "/p", "w").write(pem)
        open(t + "/i", "wb").write((h + "." + c).encode())
        open(t + "/s", "wb").write(b64d(s))
        r = subprocess.run(["openssl", "dgst", "-sha256", "-verify", t + "/p", "-signature", t + "/s", t + "/i"], capture_output=True, text=True)
    return r.stdout.strip() == "Verified OK"


def check_ticket(token, app_id):
    """(ok, claims, why). The partner's rules from the docs: kid in the JWKS, RS256 signature, iss adera, aud = own app id,
    scope activity, not expired (60 s skew)."""
    try:
        header, claims = json.loads(b64d(token.split(".")[0])), json.loads(b64d(token.split(".")[1]))
    except Exception:
        return False, {}, "not a JWT"
    jwk = jwks_key(header.get("kid"))
    if not jwk or header.get("alg") != "RS256":
        return False, claims, "unknown kid or alg"
    if not rs256_ok(token, jwk):
        return False, claims, "bad signature"
    if claims.get("iss") != "adera" or claims.get("aud") != app_id or claims.get("scope") != "activity":
        return False, claims, "wrong iss/aud/scope"
    if claims.get("exp", 0) + 60 < time.time():
        return False, claims, "expired"
    return True, claims, ""


# ---- the partner: feed and answer endpoints on 127.0.0.1 --------------------------------------------------------------------
PARTNER = {"app_id": None, "answers": {}, "feed_calls": 0}


def cards_for(alias):
    expires = (datetime.now(timezone.utc) + timedelta(hours=2)).replace(microsecond=0).isoformat().replace("+00:00", "Z")
    answered = PARTNER["answers"].get("timket-2027")
    return [
        {"id": "timket-2027", "type": "yes_no", "version": 1, "title": {"en": "Coming to Timket?", "am": "ለጥምቀት ይመጣሉ?"},
         "options": [{"value": "yes", "label": {"en": "Yes"}}, {"value": "no", "label": {"en": "No"}}],
         "expiresAt": expires, "answer": answered},
        {"id": "rate-ride-" + alias[-6:], "type": "rating", "title": "Rate your last ride", "stars": 5, "expiresAt": expires, "answer": None},
    ]


class Partner(BaseHTTPRequestHandler):
    def _claims(self):
        token = (self.headers.get("Authorization") or "").removeprefix("Bearer ")
        good, claims, _ = check_ticket(token, PARTNER["app_id"])
        return claims if good else None

    def _send(self, code, body=None, headers=None):
        data = json.dumps(body).encode() if body is not None else b""
        self.send_response(code)
        for k, v in (headers or {}).items():
            self.send_header(k, v)
        if body is not None:
            self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self):
        if self.path != "/feed":
            return self._send(404, {"error": "not_found"})
        claims = self._claims()
        if not claims:
            return self._send(401, {"error": "bad_ticket"})
        PARTNER["feed_calls"] += 1
        cards = cards_for(claims["sub"])
        etag = '"feed-' + str(abs(hash(json.dumps(cards, sort_keys=True))) % 10**8) + '"'
        if self.headers.get("If-None-Match") == etag:
            return self._send(304, None, {"ETag": etag})
        self._send(200, {"cards": cards}, {"ETag": etag, "Cache-Control": "private, max-age=60"})

    def do_POST(self):
        body = json.loads(self.rfile.read(int(self.headers.get("Content-Length", 0))) or b"{}")
        if self.path != "/answer":
            return self._send(404, {"error": "not_found"})
        claims = self._claims()
        if not claims:
            return self._send(401, {"error": "bad_ticket"})
        if body.get("cardId") != "timket-2027":
            return self._send(410, {"error": "expired"})
        if body.get("answer", {}).get("value") not in ("yes", "no"):
            return self._send(422, {"error": "invalid_answer"})
        PARTNER["answers"].setdefault("timket-2027", body["answer"])
        card = next(c for c in cards_for(claims["sub"]) if c["id"] == "timket-2027")
        card["answeredText"] = {"en": "See you at Jan Meda"}
        self._send(200, {"card": card})

    def log_message(self, *a):
        pass


partner = ThreadingHTTPServer(("127.0.0.1", 0), Partner)
threading.Thread(target=partner.serve_forever, daemon=True).start()
BASE = f"http://127.0.0.1:{partner.server_address[1]}"

handle = tempstaff.script_session("SUPER_ADMIN")  # temporary (removed at exit); the global kill needs SUPER_ADMIN
A = {"Authorization": "Bearer " + handle.token}
def admin(method, path, body=None): return staff.call(method, G + "/admin/api/v1" + path, body, A)

slug = "e2e-act-" + uuid.uuid4().hex[:6]
app_id = user_id = None
global_killed = False
try:
    print("setup (staff, through the gateway)")
    st, app = admin("POST", "/apps", {"slug": slug, "name": {"en": "E2E Activities", "am": "ሙከራ"}, "supportEmail": "support@example.com"})
    ok("app created", st in (200, 201), st); app_id = app.get("id"); PARTNER["app_id"] = app_id
    body, ctype = multipart(png(128, 128))
    st, _, _ = raw("POST", f"{G}/admin/api/v1/apps/{app_id}/logo", body, {**A, "Content-Type": ctype})
    ok("logo uploaded", st == 200, st)
    st, caps = admin("GET", "/capabilities")
    act = next((c for c in caps if c.get("key") == "activity.post"), {}) if isinstance(caps, list) else {}
    ok("activity.post is in the catalog (group Activities, no purpose needed)", act.get("group") == "Activities" and act.get("purposeRequired") is False, act)
    st, _ = admin("PUT", f"/apps/{app_id}/capabilities/activity.post", {"state": "GRANTED"})
    ok("capability activity.post granted", st == 200, st)
    st, _ = admin("POST", f"/apps/{app_id}/status", {"status": "LIVE"}); ok("app set LIVE", st == 200, st)

    st, s = admin("GET", f"/apps/{app_id}/activity-settings")
    ok("settings before any change: the defaults (off, 3 cards, 24 hours)", st == 200 and s.get("enabled") is False and s.get("maxCards") == 3 and s.get("maxHours") == 24, s)
    st, r = admin("PUT", f"/apps/{app_id}/activity-settings", {"allowedTypes": ["yes_no", "poll"]})
    ok("an unknown card type -> 400 fields.allowedTypes", st == 400 and "allowedTypes" in r.get("fields", {}), f"{st} {r}")
    st, r = admin("PUT", f"/apps/{app_id}/activity-settings", {"feedUrl": "http://partner.example.com/feed"})
    ok("plain http to another machine -> 400 fields.feedUrl", st == 400 and "feedUrl" in r.get("fields", {}), f"{st} {r}")
    st, s = admin("PUT", f"/apps/{app_id}/activity-settings", {"enabled": True, "allowedTypes": ["rating", "yes_no"], "maxCards": 3, "maxHours": 48,
                                                                "feedUrl": BASE + "/feed", "answerUrl": BASE + "/answer"})
    ok("settings set (types, limits, feed and answer on the local partner)", st == 200 and s.get("enabled") is True and s.get("allowedTypes") == ["yes_no", "rating"], f"{st} {s}")
    st, s = admin("PUT", f"/apps/{app_id}/activity-settings", {"minRefreshSeconds": 60})
    ok("merge: one field changes, the others stay", st == 200 and s.get("minRefreshSeconds") == 60 and s.get("maxHours") == 48 and s.get("feedUrl") == BASE + "/feed", s)
    st, d = admin("GET", f"/apps/{app_id}")
    ok("the app detail carries activitySettings", st == 200 and (d.get("activitySettings") or {}).get("maxHours") == 48, st)

    print("a user opens the app")
    session, user_id = userauth.signup_verified("tadesse", phone="+2519" + str(int(time.time() * 1000))[-8:])
    U = {"Authorization": "Bearer " + session}
    def user(method, path, body=None, headers=None): return staff.call(method, G + path, body, {**U, **(headers or {})})
    st, launch = user("POST", f"/api/v1/me/apps/{slug}/launch")
    ok("launch (creates the pseudonymous id)", st == 200 and launch.get("launchToken"), st)
    alias = json.loads(b64d(launch.get("launchToken", "a.e30.c").split(".")[1])).get("sub", "")
    ok("alias known from the launch token", alias.startswith("u_p_"), alias)
    ok("launch recorded last_opened_at", psql("users", f"SELECT count(*) FROM app_user_alias WHERE user_id='{user_id}' AND app_id='{app_id}' AND last_opened_at > now() - interval '5 minutes'") == "1")

    def sources(etag=None):
        h = {"If-None-Match": etag} if etag else {}
        code, data, hdrs = raw("GET", G + "/api/v1/activity-sources", None, {**U, "Accept": "application/json", **h})
        return code, (json.loads(data) if data else {}), hdrs

    def wait_for(pred, label):
        """Poll activity-sources until pred(answer) holds (settings are cached ~15 s in user-service)."""
        end = time.time() + CACHE_WAIT
        while True:
            code, body, hdrs = sources()
            if code == 200 and pred(body):
                return True, body, hdrs
            if time.time() > end:
                return False, body, hdrs
            time.sleep(2)

    def ids(body): return [s["appId"] for s in body.get("sources", [])]

    good, b, _ = wait_for(lambda b: app_id in b.get("removed", []), "no consent")
    ok("not allowed yet -> not a source, listed in removed", good and app_id not in ids(b), b)
    st, r = user("PUT", f"/api/v1/me/apps/{slug}/permissions/activity.post", {"state": "GRANTED"})
    ok("user allows activity.post", st == 200 and r.get("state") == "GRANTED", f"{st} {r}")

    print("activity sources and the ticket")
    good, b, hdrs = wait_for(lambda b: app_id in ids(b), "source")
    ok("the app is a source", good, b)
    src = next((s for s in b.get("sources", []) if s["appId"] == app_id), {})
    ok("source: name, logo, priority, feed and answer URLs", src.get("name", {}).get("am") == "ሙከራ" and src.get("logoUrl") and src.get("priority") == 10
       and src.get("feedUrl") == BASE + "/feed" and src.get("answerUrl") == BASE + "/answer", src)
    ok("source limits", src.get("limits") == {"types": ["yes_no", "rating"], "maxCards": 3, "maxHours": 48, "maxCardBytes": 4096, "minRefreshSeconds": 60}, src.get("limits"))
    ok("headers: ETag and Cache-Control private, no-cache", bool(hdrs.get("ETag")) and hdrs.get("Cache-Control") == "private, no-cache", dict(hdrs))
    ticket = src.get("ticket", "")
    good, claims, why = check_ticket(ticket, app_id)
    ok("ticket verifies against /.well-known/jwks.json (RS256, kid, iss, aud, scope, exp)", good, why)
    ok("ticket claims: sub is the alias, scope activity, lang, lim", claims.get("sub") == alias and claims.get("scope") == "activity" and claims.get("lang") == "en"
       and claims.get("lim") == {"types": ["yes_no", "rating"], "maxCards": 3, "maxHours": 48, "maxCardBytes": 4096}, claims)
    ok("ticket: 10 minutes, nothing but the agreed claims, no user id", claims.get("exp", 0) - claims.get("iat", 0) == 600
       and set(claims) == {"iss", "aud", "sub", "scope", "lang", "lim", "iat", "exp", "jti"} and user_id not in json.dumps(claims), sorted(claims))
    ok("ticketExpiresAt matches exp", src.get("ticketExpiresAt", "").startswith(datetime.fromtimestamp(claims.get("exp", 0), timezone.utc).strftime("%Y-%m-%dT%H:%M")), src.get("ticketExpiresAt"))
    good, _, why = check_ticket(ticket, str(uuid.uuid4()))
    ok("a ticket for this app is refused by another app (aud)", not good and "aud" in why, why)

    print("the phone calls the partner directly")
    st, feed, fh = raw("GET", src.get("feedUrl", BASE + "/feed"), None, {"Authorization": "Bearer " + ticket})
    cards = json.loads(feed).get("cards", []) if st == 200 else []
    ok("feed with the ticket -> 200 cards", st == 200 and [c["type"] for c in cards] == ["yes_no", "rating"], f"{st} {feed[:120]}")
    st, _, _ = raw("GET", BASE + "/feed", None, {"Authorization": "Bearer " + ticket, "If-None-Match": fh.get("ETag", "")})
    ok("feed again with its ETag -> 304", st == 304, st)
    tampered = ticket.rsplit(".", 1)[0] + "." + base64.urlsafe_b64encode(b"\x00" * 256).decode().rstrip("=")
    st, _, _ = raw("GET", BASE + "/feed", None, {"Authorization": "Bearer " + tampered})
    ok("feed with a forged signature -> 401", st == 401, st)
    answer = {"cardId": "timket-2027", "version": 1, "answer": {"value": "yes"}, "answerId": "ans_" + uuid.uuid4().hex[:8], "answeredAt": datetime.now(timezone.utc).isoformat()}
    st, res, _ = raw("POST", src.get("answerUrl", BASE + "/answer"), json.dumps(answer).encode(), {"Authorization": "Bearer " + ticket, "Content-Type": "application/json"})
    card = json.loads(res).get("card", {}) if st == 200 else {}
    ok("answer with the ticket -> 200 card with the answer filled in", st == 200 and card.get("answer") == {"value": "yes"} and card.get("answeredText"), f"{st} {res[:120]}")

    print("ETag")
    st, b2, h2 = sources(hdrs.get("ETag"))
    ok("If-None-Match equal -> 304 (no signing, no body)", st == 304 and b2 == {} and h2.get("ETag") == hdrs.get("ETag"), st)
    st, _, _ = sources('"src-something-else"')
    ok("another ETag -> 200", st == 200, st)

    print("kill switch")
    st, r = admin("POST", f"/apps/{app_id}/activities/kill", {})
    ok("kill without a reason -> 400 fields.reason", st == 400 and "reason" in r.get("fields", {}), f"{st} {r}")
    st, r = admin("POST", f"/apps/{app_id}/activities/kill", {"reason": "e2e: cards look like spam"})
    ok("kill", st == 200 and r.get("killed") is True and r.get("killReason") == "e2e: cards look like spam", f"{st} {r}")
    good, b, h_killed = wait_for(lambda b: app_id in b.get("removed", []), "killed")
    ok("killed -> not a source (no ticket), listed in removed", good and app_id not in ids(b) and ticket not in json.dumps(b), b)
    ok("the answer changed, so the old ETag gives 200", h_killed.get("ETag") != hdrs.get("ETag"))
    st, r = admin("POST", f"/apps/{app_id}/activities/unkill", {"reason": "e2e: partner fixed it"})
    ok("unkill (settings kept)", st == 200 and r.get("killed") is False and r.get("maxHours") == 48, f"{st} {r}")
    good, b, _ = wait_for(lambda b: app_id in ids(b), "unkilled")
    ok("unkilled -> a source again", good, b)

    print("global kill switch")
    st, r = admin("PUT", "/activity-settings/global", {"killAll": True, "reason": "e2e: global test"})
    global_killed = st == 200
    ok("global kill (SUPER_ADMIN)", st == 200 and r.get("killAll") is True, f"{st} {r}")
    good, b, _ = wait_for(lambda b: b.get("killAll") is True, "global")
    ok("global kill -> killAll true, no sources", good and b.get("sources") == [] and app_id in b.get("removed", []), b)
    st, r = admin("PUT", "/activity-settings/global", {"killAll": False})
    global_killed = global_killed and st != 200
    ok("global kill off", st == 200 and r.get("killAll") is False, f"{st} {r}")
    good, b, _ = wait_for(lambda b: b.get("killAll") is False and app_id in ids(b), "global off")
    ok("back after the global kill", good, b)

    print("type change")
    st, r = admin("PUT", f"/apps/{app_id}/activity-settings", {"allowedTypes": ["yes_no"]})
    ok("approved types now only yes_no", st == 200 and r.get("allowedTypes") == ["yes_no"], f"{st} {r}")
    good, b, _ = wait_for(lambda b: any(s["appId"] == app_id and s["limits"]["types"] == ["yes_no"] for s in b.get("sources", [])), "types")
    src = next((s for s in b.get("sources", []) if s["appId"] == app_id), {})
    ok("limits.types and the ticket's lim.types follow", good and check_ticket(src.get("ticket", ""), app_id)[1].get("lim", {}).get("types") == ["yes_no"], src.get("limits"))

    print("reports and dropped cards")
    st, r = user("POST", "/api/v1/activity-reports", {"appId": app_id, "cardId": "timket-2027", "reason": "BORING", "card": cards[0] if cards else {}})
    ok("a report with an unknown reason -> 400 fields.reason", st == 400 and "reason" in r.get("fields", {}), f"{st} {r}")
    st, r = user("POST", "/api/v1/activity-reports", {"appId": app_id, "cardId": "timket-2027", "reason": "MISLEADING", "note": "e2e report",
                                                     "card": cards[0] if cards else {"id": "timket-2027"}})
    ok("report -> 201 id", st == 201 and r.get("id"), f"{st} {r}"); report_id = r.get("id")
    st, r = admin("GET", f"/activity-reports?status=OPEN&appId={app_id}")
    item = (r.get("items") or [{}])[0] if isinstance(r, dict) else {}
    ok("staff see the open report with the card, not the user", st == 200 and item.get("id") == report_id and item.get("card", {}).get("id") == "timket-2027"
       and "userId" not in item and user_id not in json.dumps(r), f"{st} {item}")
    st, r = admin("POST", f"/activity-reports/{report_id}/resolve", {"status": "DISMISSED", "note": "e2e: fine"})
    ok("staff resolve it", st == 200 and r.get("status") == "DISMISSED", f"{st} {r}")
    st, r = admin("POST", f"/activity-reports/{report_id}/resolve", {"status": "ACTIONED"})
    ok("resolving again -> 409 already_resolved", st == 409 and r.get("error") == "already_resolved", f"{st} {r}")
    st, r = admin("GET", f"/activity-reports?status=OPEN&appId={app_id}")
    ok("no open report left for the app", st == 200 and r.get("items") == [], f"{st} {r}")
    st, r = user("POST", "/api/v1/activity-drops", {"items": [{"appId": app_id, "reason": "type_not_allowed", "count": 2},
                                                              {"appId": app_id, "reason": "feed_timeout", "count": 1},
                                                              {"appId": str(uuid.uuid4()), "reason": "too_large", "count": 5}]})
    ok("dropped-card counts -> 204", st == 204, f"{st} {r}")
    st, r = user("POST", "/api/v1/activity-drops", {"items": [{"appId": app_id, "reason": "type_not_allowed", "count": 0}]})
    ok("a count of 0 -> 400", st == 400, st)
    st, r = admin("GET", f"/apps/{app_id}/activity-drops?days=7")
    got = {x["reason"]: x["count"] for x in r} if isinstance(r, list) else {}
    ok("staff see today's counts per reason", st == 200 and got == {"type_not_allowed": 2, "feed_timeout": 1}, f"{st} {r}")

    print("consent withdrawn")
    st, r = user("PUT", f"/api/v1/me/apps/{slug}/permissions/activity.post", {"state": "DENIED"})
    ok("user switches activity.post off", st == 200 and r.get("state") == "DENIED", f"{st} {r}")
    st, b, _ = sources()
    ok("at once: not a source, listed in removed", st == 200 and app_id not in ids(b) and app_id in b.get("removed", []), b)

    print("access")
    st, _, _ = raw("GET", G + "/api/v1/activity-sources")
    ok("activity-sources without a session -> 401", st == 401, st)
    st, r = staff.call("GET", G + "/admin/api/v1/activity-reports", None, U)
    ok("staff reports with a user session -> 403 not_staff", st == 403 and r.get("error") == "not_staff", f"{st} {r}")
    st, r = staff.call("GET", f"{G}/admin/api/v1/apps/{app_id}/activity-settings", None, U)
    ok("staff settings with a user session -> 403 not_staff", st == 403 and r.get("error") == "not_staff", f"{st} {r}")
finally:
    print("cleanup")
    if global_killed:
        admin("PUT", "/activity-settings/global", {"killAll": False})
    if app_id:
        psql("registry", f"DELETE FROM mini_app WHERE id='{app_id}'")  # cascades: settings, capabilities, environments
        psql("users", f"DELETE FROM activity_drop_daily WHERE app_id='{app_id}'")
        psql("users", f"DELETE FROM activity_report WHERE app_id='{app_id}'")
        psql("users", f"DELETE FROM partner_event_outbox WHERE app_id='{app_id}'")
    if user_id:
        subprocess.run(["curl", "-s", "-X", "DELETE", f"{KRATOS_ADMIN}/admin/identities/{user_id}"], capture_output=True)
        for t in ("app_user_alias", "device", "consent_event", "app_consent", "activity_report"):
            psql("users", f"DELETE FROM {t} WHERE user_id='{user_id}'")
        psql("users", f"DELETE FROM app_user WHERE id='{user_id}'")
    partner.shutdown()
    handle.close()
print(f"\n{passed} passed, {failed} failed")
sys.exit(1 if failed else 0)
