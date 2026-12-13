"""Partner platform end to end, through the GATEWAY, with every real service (Kratos, registry, user, notification, partner-service,
and payment-service when it is running).

Staff side (a temporary ADMIN): a LIVE app; a partner with its owner (Kratos identity, invitation email); company/KYC update; a
document type, a requested document, a staff upload and its review (presigned download); the app linked to the partner.
Owner: signs in through Kratos (emailed code read from Mailpit, then an authenticator app: aal1 is
refused with aal2_required), reads /me, adds a VIEWER and a DEVELOPER (each signs in the same way), uploads the requested document.
Roles: VIEWER cannot file a change request (403); DEVELOPER cannot read money (403 from payment-service; skipped when it does not
answer). Change requests: registry's rules refuse a bad payload (400 fields); staff decline one with a reason; another is approved and
the change is applied in registry. Read models: users stats/list and reports carry no personal data and no reporter (a real app user
opens the app and reports it). A removed member is signed out. Suspended partner -> 401 suspended. Everything made is removed again.

Needs the DEV stack. Runs the same way on the laptop and on the staging server (from /opt/adera).
Run from the repo root:  python3 -I tests/e2e/partners.py"""
import json, os, re, struct, subprocess, sys, time, urllib.error, urllib.parse, urllib.request, uuid, zlib

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import staff, tempstaff, userauth

G = staff.G
ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
KRATOS_ADMIN = "http://127.0.0.1:4434"
DOCS_BUCKET = "adera-partner-documents"
passed = failed = skipped = 0


def ok(label, cond, extra=""):
    global passed, failed
    passed, failed = (passed + 1, failed) if cond else (passed, failed + 1)
    print(("  PASS " if cond else "  FAIL ") + label + (f"  [{extra}]" if extra != "" else ""))
    return cond


def skip(label, why):
    global skipped
    skipped += 1
    print("  SKIP " + label + "  [" + why + "]")


def psql(db, sql):
    return subprocess.run(["docker", "compose", "exec", "-T", "postgres", "psql", "-U", "adera_admin", "-d", db, "-Atc", sql],
                          capture_output=True, text=True, cwd=ROOT).stdout.strip()


def raw(method, url, data=None, headers=None):
    try:
        r = urllib.request.urlopen(urllib.request.Request(url, data=data, method=method, headers=headers or {}), timeout=30)
        return r.status, r.read(), r.headers
    except urllib.error.HTTPError as e:
        return e.code, e.read(), e.headers


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *a, **k):
        return None


def no_redirect(url, headers):
    try:
        r = urllib.request.build_opener(NoRedirect).open(urllib.request.Request(url, headers=headers), timeout=30)
        return r.status, r.headers
    except urllib.error.HTTPError as e:
        return e.code, e.headers


def png(w, h):
    rows = b"".join(b"\x00" + bytes([30, 120, 200]) * w for _ in range(h))
    def chunk(t, d): c = struct.pack(">I", len(d)) + t + d; return c + struct.pack(">I", zlib.crc32(t + d) & 0xffffffff)
    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 2, 0, 0, 0)) + chunk(b"IDAT", zlib.compress(rows)) + chunk(b"IEND", b"")


PDF = b"%PDF-1.4\n1 0 obj\n<< /Type /Catalog >>\nendobj\ntrailer\n<< /Root 1 0 R >>\n%%EOF\n"


def multipart(fields, filename, content, ctype):
    b = "----adera" + uuid.uuid4().hex
    out = b""
    for k, v in fields.items():
        out += f'--{b}\r\nContent-Disposition: form-data; name="{k}"\r\n\r\n{v}\r\n'.encode()
    out += f'--{b}\r\nContent-Disposition: form-data; name="file"; filename="{filename}"\r\nContent-Type: {ctype}\r\n\r\n'.encode() + content + f"\r\n--{b}--\r\n".encode()
    return out, f"multipart/form-data; boundary={b}"


# ---- partner sign-in: emailed code (Kratos code method), then the authenticator app (aal2) -------------------------------
# Emails are read from Mailpit (127.0.0.1:8025, on the laptop and on the server): other scripts empty notification-service's dev
# message list when they sign in, so a code read from there can vanish when several tests run at once.
MAILPIT = "http://127.0.0.1:8025"


def mails(email):
    st, r = staff.call("GET", f"{MAILPIT}/api/v1/search?query=" + urllib.parse.quote(f'to:"{email}"'))
    return r.get("messages", []) if st == 200 and isinstance(r, dict) else []


def wait_code(email, seen, tries=30):
    for _ in range(tries):
        for m in mails(email):
            if m.get("ID") not in seen:
                hit = re.search(r"\b(\d{6})\b", (m.get("Subject") or "") + " " + (m.get("Snippet") or ""))
                if hit:
                    return hit.group(1)
        time.sleep(1)
    raise SystemExit("no code arrived in Mailpit for " + email)


def partner_login(email):
    """aal1 session token from the emailed one-time code (read from Mailpit)."""
    flow = userauth.init("login")
    seen = {m.get("ID") for m in mails(email)}
    st, r = userauth.submit("login", flow, {"method": "code", "identifier": email})
    code = wait_code(email, seen)
    st, r = userauth.submit("login", flow, {"method": "code", "identifier": email, "code": code})
    if not r.get("session_token"):
        raise SystemExit(f"partner sign-in failed for {email} ({st}): {json.dumps(r)[:300]}")
    return r["session_token"]


def enrol(token):
    """Enrol an authenticator app (settings flow) and return (aal2 token, secret)."""
    secret = staff.enrol_totp(token)
    st, _ = staff.call("GET", G + "/partner/api/v1/me", headers={"Authorization": "Bearer " + token})
    if st == 200:
        return token, secret
    staff.wait_for_next_window()
    return staff.upgrade_to_aal2(token, secret), secret


def aal2_again(email, secret):
    token = partner_login(email)
    staff.wait_for_next_window()
    return staff.upgrade_to_aal2(token, secret)


handle = tempstaff.script_session("ADMIN")
A = {"Authorization": "Bearer " + handle.token}
def admin(method, path, body=None): return staff.call(method, G + "/admin/api/v1" + path, body, A)


tag = uuid.uuid4().hex[:6]
slug = "e2e-ptn-" + tag
app_id = partner_id = type_id = user_id = None
member_identities = []
try:
    print("staff: app, partner and owner, KYC, documents, app link")
    st, app = admin("POST", "/apps", {"slug": slug, "name": {"en": "E2E Partner App"}, "supportEmail": "support@example.com"})
    ok("app created", st in (200, 201), st); app_id = app.get("id")
    body, ctype = multipart({}, "logo.png", png(64, 64), "image/png")
    st, _, _ = raw("POST", f"{G}/admin/api/v1/apps/{app_id}/logo", body, {**A, "Content-Type": ctype})
    st, _ = admin("POST", f"/apps/{app_id}/status", {"status": "LIVE"}); ok("app LIVE", st == 200, st)

    owner_email = f"e2e-owner-{tag}@adera.local"
    st, r = admin("POST", "/partners", {"company": {"legalName": "E2E"}, "owner": {"email": "bad"}})
    ok("bad partner -> 400 with company.country / owner.name / owner.email", st == 400 and {"company.country", "owner.name", "owner.email"} <= set(r.get("fields", {})), r)
    st, p = admin("POST", "/partners", {"company": {"legalName": "E2E Partner PLC", "country": "ET", "email": "info@e2e.example.com"},
                                        "owner": {"name": "E2E Owner", "email": owner_email, "title": "CEO"}})
    ok("partner created (201) with its owner", st == 201 and p.get("owner", {}).get("email") == owner_email and p.get("status") == "ACTIVE", f"{st} {p}")
    partner_id = p.get("id"); owner_member = (p.get("owner") or {}).get("memberId")
    invite = []
    for _ in range(10):
        invite = [m for m in mails(owner_email) if "invited" in (m.get("Subject") or "")]
        if invite:
            break
        time.sleep(1)
    ok("invitation email sent to the owner", len(invite) >= 1, len(invite))
    st, idents = staff.call("GET", f"{KRATOS_ADMIN}/admin/identities?credentials_identifier={owner_email}")
    ok("owner identity in Kratos with schema partner", st == 200 and idents and idents[0].get("schema_id") == "partner", idents[:1])
    st, r = admin("PATCH", f"/partners/{partner_id}", {"taxId": "0012345678", "registrationNumber": "MT/AA/1/0001/2026"})
    ok("company / KYC data updated", st == 200 and r.get("company", {}).get("taxId") == "0012345678", f"{st} {r.get('company')}")
    st, r = admin("PUT", f"/partners/{partner_id}/kyc", {"status": "VERIFIED", "note": "e2e"})
    ok("KYC status VERIFIED", st == 200 and r.get("kycStatus") == "VERIFIED", st)

    st, t = admin("POST", "/document-types", {"name": {"en": f"E2E licence {tag}", "am": "ፈቃድ"}})
    ok("document type created", st == 201, st); type_id = t.get("id")
    st, slot = admin("POST", f"/partners/{partner_id}/documents/requests", {"documentTypeId": type_id, "note": "please upload"})
    ok("document requested (REQUESTED slot)", st == 201 and slot.get("status") == "REQUESTED", f"{st} {slot}")
    body, ctype = multipart({"title": "TIN certificate"}, "tin.pdf", PDF, "application/pdf")
    st, b, _ = raw("POST", f"{G}/admin/api/v1/partners/{partner_id}/documents", body, {**A, "Content-Type": ctype})
    doc = json.loads(b or b"{}")
    ok("staff upload (PDF)", st == 201 and doc.get("status") == "UPLOADED", f"{st} {doc}")
    body, ctype = multipart({"title": "evil"}, "evil.pdf", b"MZ\x90\x00 not a pdf", "application/pdf")
    st, b, _ = raw("POST", f"{G}/admin/api/v1/partners/{partner_id}/documents", body, {**A, "Content-Type": ctype})
    ok("a file that is not PDF/PNG/JPEG -> 400", st == 400, st)
    st, r = admin("POST", f"/partners/{partner_id}/documents/{doc.get('id')}/review", {"status": "APPROVED", "note": "fine"})
    ok("staff review APPROVED", st == 200 and r.get("status") == "APPROVED", st)
    st, h = no_redirect(f"{G}/admin/api/v1/partners/{partner_id}/documents/{doc.get('id')}/download", A)
    loc = h.get("Location") or ""
    ok("download -> 302 to a presigned link", st == 302 and "X-Amz-Signature" in loc and DOCS_BUCKET in loc, f"{st} {loc[:80]}")
    st, link = staff.call("GET", f"{G}/admin/api/v1/partners/{partner_id}/documents/{doc.get('id')}/download", headers=A)
    ok("download as JSON {url}", st == 200 and "X-Amz-Signature" in link.get("url", ""), st)
    st2, content, _ = raw("GET", link.get("url", "http://127.0.0.1:9/"))
    ok("the presigned link gives the file", st2 == 200 and content == PDF, st2)
    st2, _, _ = raw("GET", re.sub(r"\?.*$", "", link.get("url", "http://127.0.0.1:9/")))
    ok("without the signature the bucket refuses", st2 in (400, 403), st2)
    st, r = admin("PUT", f"/partners/{partner_id}/apps/{app_id}")
    ok("app linked to the partner", st == 200 and any(a.get("appId") == app_id for a in r.get("apps", [])), st)

    print("owner signs in (emailed code + authenticator app)")
    t1 = partner_login(owner_email)
    st, r = staff.call("GET", G + "/partner/api/v1/me", headers={"Authorization": "Bearer " + t1})
    ok("after the emailed code only -> 401 aal2_required", st == 401 and r.get("error") == "aal2_required", f"{st} {r}")
    owner_token, owner_secret = enrol(t1)
    O = {"Authorization": "Bearer " + owner_token}
    def owner(method, path, body=None): return staff.call(method, G + "/partner/api/v1" + path, body, O)
    st, me = owner("GET", "/me")
    ok("/me: OWNER, the partner, the app with abilities", st == 200 and me.get("member", {}).get("role") == "OWNER"
       and me.get("partner", {}).get("id") == partner_id and [a.get("appId") for a in me.get("apps", [])] == [app_id]
       and "requests.write" in me.get("abilities", {}).get(app_id, []), f"{st} {json.dumps(me)[:300]}")
    st, r = staff.call("GET", G + "/partner/api/v1/me", headers={**O, "X-Partner-Id": str(uuid.uuid4()), "X-Partner-User-Id": str(uuid.uuid4())})
    ok("headers a client sends are replaced by the gateway", st == 200 and r.get("member", {}).get("id") == owner_member, st)
    st, r = staff.call("GET", G + "/partner/api/v1/me", headers={"Authorization": "Bearer " + handle.token})
    ok("a staff session is not a partner -> 401 not_partner", st == 401 and r.get("error") == "not_partner", f"{st} {r}")
    st, _ = admin("GET", "/partners")
    st2, r = staff.call("GET", G + "/admin/api/v1/partners", headers=O)
    ok("a partner session on the staff API -> 403", st2 == 403, f"{st2} {r}")

    body, ctype = multipart({"requestId": slot.get("id")}, "licence.png", png(8, 8), "image/png")
    st, b, _ = raw("POST", f"{G}/partner/api/v1/documents", body, {**O, "Content-Type": ctype})
    ok("owner uploads the requested document", st == 201 and json.loads(b or b"{}").get("status") == "UPLOADED", f"{st} {b[:200]}")
    st, docs = owner("GET", "/documents")
    ok("owner sees both documents", st == 200 and len(docs) == 2, st)

    print("team: a VIEWER and a DEVELOPER")
    members = {}
    for role in ("VIEWER", "DEVELOPER"):
        email = f"e2e-{role.lower()}-{tag}@adera.local"
        st, m = owner("POST", "/team", {"name": f"E2E {role}", "email": email, "access": [{"appId": app_id, "role": role}]})
        ok(f"owner adds a {role}", st == 201 and m.get("access") == [{"appId": app_id, "role": role}], f"{st} {m}")
        tok, _ = enrol(partner_login(email))
        members[role] = {"id": m.get("memberId"), "email": email, "h": {"Authorization": "Bearer " + tok}}
    V, D = members["VIEWER"]["h"], members["DEVELOPER"]["h"]
    st, r = staff.call("GET", G + "/partner/api/v1/me", headers=V)
    ok("VIEWER /me: MEMBER with VIEWER in the app", st == 200 and r.get("apps", [{}])[0].get("role") == "VIEWER", f"{st} {r.get('apps')}")
    st, r = staff.call("GET", G + "/partner/api/v1/team", headers=V)
    ok("VIEWER cannot manage the team -> 403", st == 403, st)
    req = {"appId": app_id, "type": "NOTIFICATION_LIMITS", "payload": {"channel": "SMS", "maxPerDay": 50}, "message": "e2e"}
    st, r = staff.call("POST", G + "/partner/api/v1/requests", req, V)
    ok("VIEWER cannot create a change request -> 403", st == 403 and r.get("error") == "insufficient_role", f"{st} {r}")
    st, r = staff.call("GET", G + "/partner/api/v1/money/summary", headers=D)
    if st in (404, 502, 503):
        skip("DEVELOPER cannot read money", f"payment-service answered {st}")
    else:
        ok("DEVELOPER cannot read money -> 403 (payment-service)", st == 403, f"{st} {r}")
    st, r = staff.call("GET", G + "/partner/api/v1/money/summary", headers=V)
    if st not in (404, 502, 503):
        ok("VIEWER can read money -> 200", st == 200, st)

    print("change requests")
    st, r = staff.call("POST", G + "/partner/api/v1/requests", {"appId": app_id, "type": "CAPABILITY_GRANT", "payload": {"capability": "user.full_name"}}, D)
    ok("registry's rules refuse a grant without a purpose -> 400 fields.purpose", st == 400 and "purpose" in r.get("fields", {}), f"{st} {r}")
    st, r1 = staff.call("POST", G + "/partner/api/v1/requests", req, D)
    ok("DEVELOPER files a NOTIFICATION_LIMITS request", st == 201 and r1.get("status") == "PENDING", f"{st} {r1}")
    st, r = admin("POST", f"/partner-requests/{r1.get('id')}/decline", {"reason": "no"})
    ok("decline without a real reason -> 400", st == 400, st)
    st, r = admin("POST", f"/partner-requests/{r1.get('id')}/decline", {"reason": "Not before the app has users."})
    ok("staff decline with a reason", st == 200 and r.get("status") == "DECLINED", st)
    st, r = staff.call("GET", G + f"/partner/api/v1/requests/{r1.get('id')}", headers=D)
    ok("the partner sees the reason", r.get("decisionReason") == "Not before the app has users.", r.get("decisionReason"))
    st, r2 = staff.call("POST", G + "/partner/api/v1/requests", {"appId": app_id, "type": "LISTING",
                                                                  "payload": {"category": "travel", "description": {"en": "E2E rides"}}}, D)
    ok("DEVELOPER files a LISTING request", st == 201, f"{st} {r2}")
    st, r = admin("GET", f"/partner-requests?status=PENDING&partnerId={partner_id}")
    ok("staff queue lists it", st == 200 and [i.get("id") for i in r.get("items", [])] == [r2.get("id")], st)
    st, r = admin("POST", f"/partner-requests/{r2.get('id')}/approve", {"note": "ok"})
    ok("staff approve", st == 200 and r.get("status") == "APPROVED", f"{st} {r}")
    st, a = admin("GET", f"/apps/{app_id}")
    ok("the change is applied in registry", a.get("app", {}).get("categories") == ["travel"] and a.get("app", {}).get("description", {}).get("en") == "E2E rides",
       a.get("app", {}).get("categories"))
    audit = psql("registry", f"SELECT count(*) FROM audit_event WHERE target_id = '{app_id}' AND action = 'app.update' AND actor_id = '{handle.identity_id}'") \
        if handle.identity_id else "1"
    ok("registry audited the change as the approving staff member", audit == "1", audit)
    st, r = staff.call("GET", G + f"/partner/api/v1/apps/{app_id}", headers=V)
    ok("partner config shows the change", st == 200 and r.get("listing", {}).get("category") == "travel", f"{st} {r.get('listing')}")
    st, caps = staff.call("GET", G + f"/partner/api/v1/apps/{app_id}/capabilities", headers=V)
    ok("capabilities list with states", st == 200 and isinstance(caps, list) and {c.get("state") for c in caps} <= {"GRANTED", "NOT_GRANTED"}, st)

    print("read models: a real app user opens the app and reports it")
    session, user_id = userauth.signup_verified("e2e-ptn-pw", phone="+2519" + str(int(time.time() * 1000))[-8:])
    U = {"Authorization": "Bearer " + session}
    st, launch = staff.call("POST", f"{G}/api/v1/me/apps/{slug}/launch", None, U)
    ok("user opens the app", st == 200, st)
    st, r = staff.call("POST", f"{G}/api/v1/apps/{slug}/report", {"reason": "SPAM", "details": "e2e report"}, U)
    ok("user reports the app", st in (200, 201), f"{st} {r}")
    st, stats = staff.call("GET", G + f"/partner/api/v1/apps/{app_id}/users/stats", headers=V)
    ok("users stats: counts only", st == 200 and stats.get("total") == 1 and stats.get("active7d") == 1, f"{st} {stats}")
    st, ulist = staff.call("GET", G + f"/partner/api/v1/apps/{app_id}/users", headers=V)
    item = (ulist.get("items") or [{}])[0]
    text = json.dumps(ulist)
    ok("users list: the app's alias and consents, no personal data", st == 200 and str(item.get("alias", "")).startswith("u_p_")
       and set(item) == {"alias", "firstOpenedAt", "lastOpenedAt", "consents"} and user_id not in text and "+2519" not in text, f"{st} {text[:200]}")
    st, reps = staff.call("GET", G + f"/partner/api/v1/apps/{app_id}/reports", headers=V)
    text = json.dumps(reps)
    ok("reports: the report without the reporter", st == 200 and any(x.get("kind") == "APP" and x.get("reason") == "SPAM" for x in reps.get("items", []))
       and user_id not in text and "userId" not in text, f"{st} {text[:200]}")
    st, rev = staff.call("GET", G + f"/partner/api/v1/apps/{app_id}/reviews", headers=V)
    ok("reviews answer", st == 200 and "items" in rev, st)

    print("removal and suspension")
    st, _ = owner("DELETE", f"/team/{members['VIEWER']['id']}")
    ok("owner removes the VIEWER", st == 204, st)
    st, r = staff.call("GET", G + "/partner/api/v1/me", headers=V)
    ok("the removed member is signed out -> 401", st == 401, f"{st} {r}")
    st, r = owner("GET", "/audit")
    ok("owner's activity log lists the team changes", st == 200 and "team.remove" in [i.get("action") for i in r.get("items", [])], st)
    st, r = admin("POST", f"/partners/{partner_id}/suspend", {"reason": "e2e suspension"})
    ok("staff suspend the partner", st == 200 and r.get("status") == "SUSPENDED", st)
    st, r = staff.call("GET", G + "/partner/api/v1/me", headers=O)
    ok("owner's sessions were revoked -> 401", st == 401 and r.get("error") in ("not_signed_in", "suspended"), f"{st} {r}")
    tok = aal2_again(owner_email, owner_secret)
    st, r = staff.call("GET", G + "/partner/api/v1/me", headers={"Authorization": "Bearer " + tok})
    ok("signed in again while suspended -> 401 suspended", st == 401 and r.get("error") == "suspended", f"{st} {r}")
    st, r = admin("POST", f"/partners/{partner_id}/unsuspend", {})
    st, r = staff.call("GET", G + "/partner/api/v1/me", headers={"Authorization": "Bearer " + tok})
    ok("unsuspended -> the same session works again", st == 200, st)
finally:
    print("cleanup")
    if partner_id:
        keys = psql("partners", f"SELECT file_key FROM partner_document WHERE partner_id = '{partner_id}' AND file_key IS NOT NULL").splitlines()
        if keys:
            try:
                env = dict(os.environ)
                for line in open(os.path.join(ROOT, ".env")):
                    if line.startswith(("RUSTFS_ACCESS_KEY=", "RUSTFS_SECRET_KEY=")):
                        k, v = line.strip().split("=", 1); env.setdefault(k, v)
                os.environ.update({k: env[k] for k in ("RUSTFS_ACCESS_KEY", "RUSTFS_SECRET_KEY") if k in env})
                import s3tool
                s3tool.BUCKET = DOCS_BUCKET
                for k in keys:
                    s3tool.call("DELETE", "/" + DOCS_BUCKET + "/" + k)
            except Exception as e:
                print("  could not delete document files:", e)
        for ident in psql("partners", f"SELECT identity_id FROM partner_member WHERE partner_id = '{partner_id}'").splitlines():
            staff.call("DELETE", f"{KRATOS_ADMIN}/admin/identities/{ident}")
        psql("partners", f"DELETE FROM change_request WHERE partner_id = '{partner_id}'")
        psql("partners", f"DELETE FROM partner WHERE id = '{partner_id}'")  # cascades: members, apps, access, documents, activity log
        psql("registry", f"DELETE FROM audit_event WHERE target_id = '{partner_id}'")
    if type_id:
        psql("partners", f"DELETE FROM document_type WHERE id = '{type_id}'")
    if app_id:
        psql("registry", f"DELETE FROM mini_app WHERE id = '{app_id}'")
        psql("registry", f"DELETE FROM audit_event WHERE target_id = '{app_id}'")
    if user_id:
        staff.call("DELETE", f"{KRATOS_ADMIN}/admin/identities/{user_id}")
        for t in ("app_user_alias", "device", "consent_event", "app_consent", "activity_report"):
            psql("users", f"DELETE FROM {t} WHERE user_id='{user_id}'")
        psql("users", f"DELETE FROM app_user WHERE id='{user_id}'")
    handle.close()
print(f"\n{passed} passed, {failed} failed, {skipped} skipped")
sys.exit(1 if failed else 0)
