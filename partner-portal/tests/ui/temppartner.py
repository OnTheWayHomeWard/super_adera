"""A TEMPORARY partner company for the portal walkthrough, made through the staff API and removed again.

  create  ->  a temporary staff ADMIN (tests/e2e/tempstaff.py, removed right after) creates:
              a mini app (temp slug), a partner company with its OWNER (tempowner-xxxx@adera.local), links the app to it,
              grants the app one capability, adds a KYC document type and asks the partner for one document.
              Prints the owner's address on the last line; the ids go to tests/ui/out/.temppartner-<email>.json.
  remove <owner email>  ->  deletes everything create made, plus what the walkthrough made inside the partner
              (members and their Kratos identities, requests, documents, audit), the one-time-code emails and the app.

Dev stack only (refuses when notification-service's /dev/messages does not answer).
Run from the repo root:  python3 -I partner-portal/tests/ui/temppartner.py create|remove <email>|clean"""
import json, os, re, subprocess, sys, uuid, hashlib

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.abspath(os.path.join(HERE, "..", "..", ".."))
sys.path.insert(0, os.path.join(ROOT, "tests", "e2e"))
import staff, tempstaff  # noqa: E402

G = staff.G
KRATOS_ADMIN = "http://127.0.0.1:4434"
PREFIX = "tempowner-"
DOMAIN = "adera.local"
OUT = os.path.join(HERE, "out")


def psql(db, sql):
    r = subprocess.run(["docker", "compose", "exec", "-T", "postgres", "psql", "-U", "adera_admin", "-d", db, "-v", "ON_ERROR_STOP=1", "-Atc", sql],
                       capture_output=True, text=True, cwd=ROOT)
    if r.returncode != 0:
        raise RuntimeError("psql failed on " + db + ": " + r.stderr.strip()[:300])
    return r.stdout.strip()


def state_path(email):
    return os.path.join(OUT, ".temppartner-" + re.sub(r"[^a-z0-9]", "_", email.lower()) + ".json")


def create():
    tempstaff.require_dev_stack()
    os.makedirs(OUT, exist_ok=True)
    tag = uuid.uuid4().hex[:6]
    email = f"{PREFIX}{tag}@{DOMAIN}"
    made = {"email": email}
    handle = tempstaff.open_session("ADMIN")
    A = {"Authorization": "Bearer " + handle.token}

    def admin(method, path, body=None):
        st, res = staff.call(method, G + "/admin/api/v1" + path, body, A)
        if st >= 300:
            raise SystemExit(f"{method} {path} -> {st}: {json.dumps(res)[:300]}")
        return res

    try:
        app = admin("POST", "/apps", {"slug": f"ui-portal-{tag}", "name": {"en": f"Portal Test {tag}", "am": "ሙከራ"},
                                      "description": {"en": "A temporary app for the partner portal walkthrough."}, "supportEmail": "support@example.com"})
        made["appId"] = app["id"]
        admin("PUT", f"/apps/{app['id']}/capabilities/notify.inapp", {"state": "GRANTED"})
        partner = admin("POST", "/partners", {
            "company": {"legalName": f"Portal Test Trading {tag} PLC", "tradeName": f"Portal Test {tag}", "country": "ET",
                        "registrationNumber": f"REG-{tag}", "address": "Bole, Addis Ababa", "email": f"info-{tag}@example.com"},
            "owner": {"name": "Temp Owner", "email": email, "title": "Director"}})
        made["partnerId"] = partner["id"]
        admin("PUT", f"/partners/{partner['id']}/apps/{app['id']}")
        dtype = admin("POST", "/document-types", {"name": {"en": f"Trade licence {tag}"}, "description": "UI test", "active": True})
        made["documentTypeId"] = dtype["id"]
        admin("POST", f"/partners/{partner['id']}/documents/requests", {"documentTypeId": dtype["id"], "note": "The current one, please."})
    except BaseException:
        with open(state_path(email), "w") as fh:
            json.dump(made, fh)
        handle.close()
        remove(email)
        raise
    handle.close()
    with open(state_path(email), "w") as fh:
        json.dump(made, fh)
    print(email)


def remove(email):
    if not (email.startswith(PREFIX) and email.endswith("@" + DOMAIN)):
        raise SystemExit("refusing to remove something that is not a temporary partner: " + email)
    made = {}
    if os.path.exists(state_path(email)):
        made = json.load(open(state_path(email)))
    errors = []

    def attempt(label, fn):
        try:
            fn()
        except BaseException as e:  # keep cleaning
            errors.append(f"{label}: {e}")

    pid = made.get("partnerId")
    if not pid:
        try:
            pid = psql("partners", f"SELECT partner_id FROM partner_member WHERE lower(email) = '{email.lower()}' LIMIT 1") or None
        except BaseException as e:
            errors.append(f"find partner: {e}")
    emails = [email]
    if pid:
        try:
            rows = psql("partners", f"SELECT id || ' ' || identity_id || ' ' || email FROM partner_member WHERE partner_id = '{pid}'")
            for line in rows.splitlines():
                member, identity, addr = line.split(" ", 2)
                emails.append(addr)
                attempt("kratos " + addr, lambda i=identity: staff.call("DELETE", f"{KRATOS_ADMIN}/admin/identities/{i}"))
                # payment-service writes partner actions to the central audit log with the member id as actor
                attempt("audit " + addr, lambda m=member: psql("registry", f"DELETE FROM audit_event WHERE actor_id = '{m}'"))
        except BaseException as e:
            errors.append(f"members: {e}")
        attempt("payout accounts", lambda: psql("payments", f"DELETE FROM withdrawal WHERE partner_id = '{pid}'; DELETE FROM payout_account WHERE partner_id = '{pid}'") if psql("payments", "SELECT to_regclass('payout_account') IS NOT NULL") == "t" else None)
        attempt("partner rows", lambda: psql("partners", f"DELETE FROM change_request WHERE partner_id = '{pid}'; DELETE FROM partner WHERE id = '{pid}'"))
    # an identity that never got a member row (a failed create)
    st, found = staff.call("GET", KRATOS_ADMIN + "/admin/identities?credentials_identifier=" + email)
    if st == 200 and isinstance(found, list):
        for ident in found:
            attempt("kratos owner", lambda i=ident["id"]: staff.call("DELETE", f"{KRATOS_ADMIN}/admin/identities/{i}"))
    if made.get("documentTypeId"):
        attempt("document type", lambda: psql("partners", f"DELETE FROM document_type WHERE id = '{made['documentTypeId']}'"))
    if made.get("appId"):
        app = made["appId"]
        attempt("app", lambda: psql("registry", f"DELETE FROM mini_app WHERE id = '{app}'"))
        attempt("app audit", lambda: psql("registry", f"DELETE FROM audit_event WHERE app_id = '{app}' OR target_id = '{app}'"))
    for addr in set(emails):
        h = hashlib.sha256(addr.strip().lower().encode()).hexdigest()
        attempt("send_log " + addr, lambda h=h: psql("notification", f"DELETE FROM send_log WHERE channel = 'EMAIL' AND recipient_hash = '{h}'"))
    for f in os.listdir(OUT) if os.path.isdir(OUT) else []:
        if re.sub(r"[^a-z0-9]", "_", email.lower()) in f:
            attempt("file " + f, lambda f=f: os.remove(os.path.join(OUT, f)))
    if errors:
        print("temppartner: cleanup problems for " + email + ": " + "; ".join(errors), file=sys.stderr)


def clean():
    tempstaff.require_dev_stack()
    rows = psql("partners", f"SELECT DISTINCT email FROM partner_member WHERE email LIKE '{PREFIX}%@{DOMAIN}'")
    emails = set(rows.splitlines())
    for f in os.listdir(OUT) if os.path.isdir(OUT) else []:
        m = re.match(r"\.temppartner-(tempowner_[0-9a-f]{6})_adera_local\.json$", f)
        if m:
            emails.add(m.group(1).replace("_", "-", 1) + "@" + DOMAIN)
    for e in sorted(emails):
        print("removing", e)
        remove(e)
    return len(emails)


if __name__ == "__main__":
    args = sys.argv[1:]
    if args[:1] == ["create"]:
        create()
    elif args[:1] == ["remove"] and len(args) == 2:
        tempstaff.require_dev_stack()
        remove(args[1])
    elif args[:1] == ["clean"]:
        print("removed", clean(), "temporary partner(s)")
    else:
        print(__doc__)
        sys.exit(2)
