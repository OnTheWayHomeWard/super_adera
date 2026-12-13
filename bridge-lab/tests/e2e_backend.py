"""Bridge Lab backend against the REAL dev stack (no super app needed). Needs: the stack up, seed.py run, the bridge-lab container up.

  1. sign in as Demo Abebe (+251900000001, password) and get a real launch token: POST /api/v1/me/apps/bridge-lab/launch
  2. the launch url is the registered entryUrl + &launch=<token>
  3. Bridge Lab's backend verifies it against the JWKS (iss, aud, exp, env, kid, RS256); a replay is flagged
  4. seven tampered copies (signature, claims, alg none, HS256, unknown kid, garbage, other app) are rejected
  5. signed profile call through Bridge Lab (ADERA-SIG-1), Adera's response signature verifies, X-Request-Id logged
  6. consent changed through the USER API (the menu switch) -> the signed user.consent_changed callback reaches Bridge Lab
  7. the profile follows the consent (fullName present / 403 consent_required DENIED)
  8. in-app notification: 202 -> SENT, and the signed notification.status callback arrives
  9. the receiver refuses forged callbacks and recognises a duplicate delivery
 10. DEV synthetic users and badly signed partner calls answer as documented
 11. the backend log stream (SSE) carries the launch, partner and callback entries
 12. activities (when the stack has them): consent activity.post, GET /api/v1/activity-sources lists Bridge Lab with a ticket,
     Bridge Lab's feed answers 200 with a new card and 304 on its ETag, an answer is stored, repeated idempotently, a value not
     offered is 422, a second answer is 409; a launch token is refused as a ticket
Run: python3 -I bridge-lab/tests/e2e_backend.py      (LAB=http://localhost:8095 by default)
What it changes: Demo Abebe's consents for the Bridge Lab app (user.full_name, notify.inapp, activity.post) and two in-app messages
from Bridge Lab in his inbox; one closed yes_no activity (with his answer) in Bridge Lab's activity store. Nothing of the demo apps is touched."""
import json, os, sys, time, urllib.error, urllib.request, uuid

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.abspath(os.path.join(HERE, "..", ".."))
sys.path.insert(0, os.path.join(ROOT, "tests", "e2e"))
import staff  # noqa: E402
import userauth  # noqa: E402

G = staff.G
LAB = os.environ.get("LAB", "http://localhost:8095")
SESSION = "e2e" + uuid.uuid4().hex[:12]
CONFIG = json.load(open(os.path.join(ROOT, "bridge-lab", ".local", "config.json")))
results = []


def ok(label, cond, extra=""):
    results.append((label, bool(cond)))
    print(("PASS " if cond else "FAIL ") + label + ("" if cond or not extra else "  -> " + str(extra)[:400]), flush=True)
    return cond


def lab(method, path, body=None, session=SESSION):
    data = json.dumps(body).encode() if body is not None else None
    headers = {"Content-Type": "application/json", "X-Lab-Session": session}
    if os.environ.get("BRIDGE_LAB_OPERATOR_TOKEN"):  # the composer API (activities) needs it when the server has one
        headers["X-Operator-Token"] = os.environ["BRIDGE_LAB_OPERATOR_TOKEN"]
    req = urllib.request.Request(LAB + path, data=data, method=method, headers=headers)
    try:
        with urllib.request.urlopen(req, timeout=60) as r:
            raw, code = r.read(), r.status
    except urllib.error.HTTPError as e:
        raw, code = e.read(), e.code
    try:
        return code, json.loads(raw or b"{}")
    except ValueError:
        return code, {"_raw": raw[:200].decode(errors="replace")}


def user(method, path, token, body=None):
    return staff.call(method, G + path, body, {"Authorization": "Bearer " + token})


def wait_callback(match, since, timeout=30):
    end = time.time() + timeout
    while time.time() < end:
        _, r = lab("GET", f"/api/callbacks?since={since}")
        for c in r.get("callbacks", []):
            if c.get("selftest"):
                continue
            if all((c.get("event") == v) if k == "event" else ((c.get("body") or {}).get(k) == v) for k, v in match.items()):
                return c
        time.sleep(1)
    return None


def last_seq():
    _, r = lab("GET", "/api/callbacks?since=999999999")
    return r.get("last", 0)


def main():
    st, h = lab("GET", "/healthz")
    if not ok("Bridge Lab container answers and is seeded", st == 200 and h.get("appId") == CONFIG["appId"] and h.get("key"), h):
        return
    # 1. sign in (password) and launch
    st, s = userauth.login_verified("+251900000001", "kebede")
    token = s.get("session_token")
    if not ok("Demo Abebe signs in with his password", token, f"{st} {json.dumps(s)[:200]}"):
        return
    st, launch = user("POST", "/api/v1/me/apps/bridge-lab/launch", token)
    ok("launch -> 200 with a token, 300 s", st == 200 and launch.get("launchToken") and launch.get("expiresInSeconds") == 300, f"{st} {launch}")
    tok = launch["launchToken"]
    ok("2. url = registered entryUrl + &launch=<token>", launch.get("url") == CONFIG["entryUrl"] + "&launch=" + tok, launch.get("url", "")[:80])
    # 3. verify
    st, v = lab("POST", "/api/launch/verify", {"token": tok, "label": "e2e"})
    claims = v.get("claims") or {}
    ok("3. the backend verifies the real token (RS256, kid, iss, aud, exp, env)", v.get("valid") and claims.get("aud") == CONFIG["appId"] and claims.get("iss") == "adera" and claims.get("env") == "dev", v.get("reason"))
    ok("   every mandatory check reported ok", all(c["ok"] for c in v.get("checks", []) if c["mandatory"]), v.get("checks"))
    ok("   exp - iat = 300 and sub is a pseudonymous id", claims.get("exp", 0) - claims.get("iat", 0) == 300 and claims.get("sub", "").startswith("u_p_"), claims)
    alias = claims.get("sub")
    st, again = lab("POST", "/api/launch/verify", {"token": tok, "label": "e2e replay"})
    ok("   the same token again is flagged as a replay (still valid)", again.get("valid") and again.get("replay") is True, again.get("reason"))
    # 4. tampered
    st, t = lab("POST", "/api/launch/tampered", {"token": tok})
    probes = t.get("probes", [])
    ok("4. seven tampered/foreign copies are all rejected by the right check", len(probes) == 7 and all(p["ok"] for p in probes), [(p["name"], p["failingCheck"]) for p in probes])
    # 5. profile
    st, p = lab("POST", "/api/partner/profile", {})
    ok("5. signed profile call: 200, alias = sub", p.get("status") == 200 and (p.get("body") or {}).get("alias") == alias, p.get("body"))
    ok("   Adera's response signature verifies", (p.get("responseSignature") or {}).get("verified"), p.get("responseSignature"))
    ok("   X-Request-Id and a trace id are recorded", p.get("requestId") and len(p.get("traceId", "")) == 32, (p.get("requestId"), p.get("traceId")))
    ok("   the signature itself is not shown (only its start)", "..." in (p.get("requestHeaders") or {}).get("X-Adera-Signature", ""))
    # 6. consent via the user API -> callback
    mark = last_seq()
    st, r = user("PUT", "/api/v1/me/apps/bridge-lab/permissions/user.full_name", token, {"state": "GRANTED"})
    ok("6. user API: switch user.full_name on (the menu switch)", st == 200 and r.get("state") == "GRANTED", f"{st} {r}")
    c = wait_callback({"event": "user.consent_changed", "capability": "user.full_name", "state": "GRANTED"}, mark)
    ok("   signed user.consent_changed GRANTED reached Bridge Lab and verified", c and c.get("verified") and (c.get("body") or {}).get("alias") == alias, c)
    st, p = lab("POST", "/api/partner/profile", {"fields": ["user.full_name"]})
    ok("7. profile ?fields=user.full_name -> 200 with fullName", p.get("status") == 200 and (p.get("body") or {}).get("fullName"), p.get("body"))
    mark = last_seq()
    st, r = user("PUT", "/api/v1/me/apps/bridge-lab/permissions/user.full_name", token, {"state": "DENIED"})
    c = wait_callback({"event": "user.consent_changed", "capability": "user.full_name", "state": "DENIED"}, mark)
    ok("   switched off -> callback DENIED", c and c.get("verified"), c)
    st, p = lab("POST", "/api/partner/profile", {"fields": ["user.full_name"]})
    b = p.get("body") or {}
    ok("   profile ?fields=user.full_name -> 403 consent_required DENIED", p.get("status") == 403 and b.get("error") == "consent_required" and b.get("state") == "DENIED", p.get("body"))
    # 8. notification
    st, r = user("PUT", "/api/v1/me/apps/bridge-lab/permissions/notify.inapp", token, {"state": "GRANTED"})
    ok("8. user API: switch notify.inapp on", st == 200, f"{st} {r}")
    mark = last_seq()
    st, n = lab("POST", "/api/partner/notify", {"kind": "inapp", "params": {"text": "Bridge Lab e2e check"}})
    nb = n.get("body") or {}
    ok("   in-app message -> 202 QUEUED IN_APP", n.get("status") == 202 and nb.get("status") == "QUEUED" and nb.get("channel") == "IN_APP", n.get("body"))
    ext = nb.get("externalId")
    final = None
    for _ in range(20):
        st, s2 = lab("GET", f"/api/partner/notifications/{ext}")
        final = (s2.get("body") or {}).get("status")
        if final in ("SENT", "FAILED", "UNREACHABLE", "SUPPRESSED", "EXPIRED"):
            break
        time.sleep(1)
    ok("   it ends SENT", final == "SENT", final)
    c = wait_callback({"event": "notification.status", "externalId": ext}, mark, 40)
    ok("   signed notification.status callback arrived and verified", c and c.get("verified") and (c.get("body") or {}).get("status") == "SENT", c)
    # 9. receiver self-tests
    st, r = lab("POST", "/api/callbacks/selftest", {"kind": "unsigned"})
    ok("9. an unsigned callback is refused (401)", r.get("status") == 401, r)
    st, r = lab("POST", "/api/callbacks/selftest", {"kind": "forged"})
    ok("   a callback signed with another key under Adera's key id is refused (401)", r.get("status") == 401, r)
    st, r = lab("POST", "/api/callbacks/selftest", {"kind": "duplicate"})
    ok("   the last real callback delivered again is recognised as a duplicate", r.get("duplicate") is True and r.get("status") == 204, r)
    # 10. synthetic users and bad signatures
    want = {"ok": (200, None), "noconsent": (403, "NOT_ASKED"), "denied": (403, "DENIED"), "blocked": (403, "BLOCKED"), "unreachable": (422, None)}
    good = True
    for k, (code, state) in want.items():
        st, r = lab("POST", "/api/partner/profile", {"alias": "u_p_test_" + k, "fields": ["user.full_name"]})
        good &= r.get("status") == code and (state is None or (r.get("body") or {}).get("state") == state)
    ok("10. DEV synthetic users answer 200 / 403 NOT_ASKED / DENIED / BLOCKED / 422", good)
    codes = {}
    for mode in ("bad-signature", "stale-timestamp", "unknown-key", "missing-signature"):
        st, r = lab("POST", "/api/partner/profile", {"alias": "u_p_test_ok", "mode": mode})
        codes[mode] = (r.get("status"), (r.get("body") or {}).get("error"))
    ok("    badly signed calls -> 401 invalid_signature / stale_timestamp / unknown_key / missing_signature",
       codes == {"bad-signature": (401, "invalid_signature"), "stale-timestamp": (401, "stale_timestamp"), "unknown-key": (401, "unknown_key"), "missing-signature": (401, "missing_signature")}, codes)
    st, r = lab("POST", "/api/partner/profile", {}, session="e2e-nolaunch-" + uuid.uuid4().hex[:6])
    ok("    a session without a verified launch token cannot call the partner API for a user (409 no_launch)", st == 409 and r.get("error") == "no_launch", r)
    # 11. the log stream
    req = urllib.request.Request(LAB + "/api/log/stream?s=" + SESSION, headers={"Accept": "text/event-stream"})
    kinds = set()
    with urllib.request.urlopen(req, timeout=10) as resp:
        buf = b""
        t0 = time.time()
        while time.time() - t0 < 4:
            line = resp.readline()
            if not line:
                break
            if line.startswith(b"data: "):
                try:
                    kinds.add(json.loads(line[6:]).get("kind"))
                except ValueError:
                    pass
            if {"launch", "partner", "callback"} <= kinds:
                break
    ok("11. the SSE log stream carries launch, partner and callback entries for this user", {"launch", "partner", "callback"} <= kinds, kinds)
    # 12. activities
    activities_check(token, alias, tok)
    # report upload round trip
    st, r = lab("POST", "/api/report", {"markdown": "# test", "counts": {}})
    st2, md = 0, None
    try:
        with urllib.request.urlopen(LAB + r.get("md", "/x"), timeout=10) as resp:
            st2, md = resp.status, resp.read().decode()
    except urllib.error.HTTPError as e:
        st2 = e.code
    ok("    report upload and Markdown download", st == 200 and st2 == 200 and md == "# test", (st, st2))
    passed = sum(1 for _, c in results if c)
    print(f"\n{passed}/{len(results)} checks passed")
    return passed == len(results)


def raw(method, url, headers=None, body=None):
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(url, data=data, method=method, headers={"Content-Type": "application/json", **(headers or {})})
    try:
        with urllib.request.urlopen(req, timeout=30) as r:
            return r.status, Headers(r.headers.items()), r.read()
    except urllib.error.HTTPError as e:
        return e.code, Headers(e.headers.items()), e.read()


class Headers(dict):
    """Header names are case-insensitive (a proxy may send "Etag" for "ETag"), so look them up that way."""
    def __init__(self, items):
        super().__init__((k.lower(), v) for k, v in items)

    def get(self, key, default=None):
        return super().get(key.lower(), default)


def activities_check(token, alias, launch_token):
    st, src = user("GET", "/api/v1/activity-sources", token)
    if st == 404:
        print("SKIP 12. activities: GET /api/v1/activity-sources -> 404 (not on this stack yet)")
        return
    st, r = user("PUT", "/api/v1/me/apps/bridge-lab/permissions/activity.post", token, {"state": "GRANTED"})
    ok("12. user API: switch activity.post on", st == 200, f"{st} {r}")
    st, made = lab("POST", "/api/activities/preset", {"preset": "sample_yes_no"})
    if not ok("    Bridge Lab composer API: a yes_no card for every user", st == 201, made):
        return
    card_id = made["activities"][0]["id"]
    st, src = user("GET", "/api/v1/activity-sources", token)
    me = next((x for x in (src.get("sources") or []) if x.get("appId") == CONFIG["appId"]), None)
    if not ok("    activity-sources lists Bridge Lab with a ticket and its feed/answer URLs", st == 200 and me and me.get("ticket"), f"{st} {json.dumps(src)[:300]}"):
        return
    ok("    the URLs are Bridge Lab's", me["feedUrl"] == CONFIG.get("activityFeedUrl") and me["answerUrl"] == CONFIG.get("activityAnswerUrl"), (me["feedUrl"], me["answerUrl"]))
    feed = LAB + "/adera/activities"  # the registered URL is as the phone sees it; this script reaches the same server here
    answer = LAB + "/adera/activity-answers"
    auth = {"Authorization": "Bearer " + me["ticket"]}
    st, h, b = raw("GET", feed, auth)
    cards = json.loads(b or b"{}").get("cards", [])
    ok("    feed with the ticket -> 200 with the new card, ETag, Cache-Control max-age", st == 200 and any(c["id"] == card_id for c in cards) and h.get("ETag") and "max-age" in h.get("Cache-Control", ""), (st, h.get("ETag"), h.get("Cache-Control")))
    st2, _, _ = raw("GET", feed, {**auth, "If-None-Match": h.get("ETag", "")})
    ok("    the same ETag -> 304", st2 == 304, st2)
    st3, _, _ = raw("GET", feed, {"Authorization": "Bearer " + launch_token})
    ok("    a launch token is not a ticket -> 401", st3 == 401, st3)
    body = {"cardId": card_id, "version": 1, "answer": {"value": "yes"}, "answerId": "e2e_" + uuid.uuid4().hex[:10], "answeredAt": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime())}
    st, _, b = raw("POST", answer, auth, {**body, "answer": {"value": "maybe"}, "answerId": "e2e_bad_" + uuid.uuid4().hex[:6]})
    ok("    an answer that was not offered -> 422 invalid_answer", st == 422 and json.loads(b).get("error") == "invalid_answer", b[:200])
    st, _, b = raw("POST", answer, auth, body)
    c = json.loads(b or b"{}").get("card") or {}
    ok("    the answer -> 200 with the card answered", st == 200 and c.get("answer") == {"value": "yes"} and c.get("answeredText"), b[:300])
    st, _, b = raw("POST", answer, auth, body)
    ok("    the same answerId again -> 200, the same answer (idempotent)", st == 200 and (json.loads(b).get("card") or {}).get("answer") == {"value": "yes"}, b[:200])
    st, _, b = raw("POST", answer, auth, {**body, "answerId": "e2e_" + uuid.uuid4().hex[:10], "answer": {"value": "no"}})
    ok("    another answerId for the same card -> 409 already_answered", st == 409, b[:200])
    st, mine = lab("GET", "/api/activities/mine")
    ok("    Bridge Lab recorded the feed and answer calls for this user", mine.get("alias") == alias and any(x["kind"] == "answer" for x in mine.get("calls", [])), mine.get("alias"))
    lab("POST", f"/api/activities/{card_id}/close")


if __name__ == "__main__":
    sys.exit(0 if main() else 1)
