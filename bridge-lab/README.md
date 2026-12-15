# Bridge Lab

A **test mini app** for the Adera super app. You open it *inside the real super app* and walk through a checklist of
manual, step-by-step tests that cover every way the super app and a mini app interact: the launch token, the
`window.adera` bridge and each of its outcomes and error codes, the permission dialog, the settings sheet, location,
deep links, the partner calls a mini app's backend makes (profile, notifications) and the callbacks Adera sends it.

It is **not a product and not an auto-runner**. A human taps Allow / Deny, opens the menu, pauses the app in the
backoffice and so on. Bridge Lab does the mini-app side of each step, shows *expected vs actual*, logs every message in
both directions and every backend call, and tells you plainly what the super app has not built yet.

Source of truth: `docs/guides/app-permissions/` (bridge-spec, super-app-api, mini-app, scenario, errors, known-issues),
`docs/guides/partner-api/`, `docs/guides/app-notifications/`, `docs/guides/app-catalog/`, `docs/guides/app-banners/`,
`docs/src/14-bridge-consent.html`, `docs/src/17-activities.html` (Activities).

Bridge Lab is also the **reference mini-app side of Activities**: it serves an activity feed and takes answers exactly as the
contract says, and its **composer** (`/activities.html`) lets a tester make cards of every type, per-user variants and
rule-breaking cards to test the super app's Activity tab by hand.

## Contents

1. [What is inside](#what-is-inside)
2. [Ports and URLs](#ports-and-urls)
3. [Run it (dev laptop)](#run-it-dev-laptop)
4. [Register it (seed)](#register-it-seed)
5. [Open it from the super app](#open-it-from-the-super-app)
6. [Reading results and logs](#reading-results-and-logs)
7. [Automated checks](#automated-checks)
8. [Activities](#activities)
9. [Payments](#payments)
10. [Staging (157.245.133.250)](#staging-157245133250)
11. [Configuration](#configuration)
12. [Design](#design)
13. [The full test list](#the-full-test-list)

## What is inside

```
bridge-lab/
  README.md              this file
  Dockerfile             one container: Node 22, no npm dependencies
  docker-compose.yml     its own compose file; joins the Adera network (adera_default)
  server/                the backend (plain node:http)
    server.js            static files, JSON API, SSE log stream, callback receiver
    launch.js            launch-token verification against the Adera JWKS
    partner.js           ADERA-SIG-1 signing (RS256), response-signature check, callback check
    logbook.js           per-session in-memory log (last 500 entries) + SSE fan-out
    activities.js        the activity feed (GET /adera/activities) and answers (POST /adera/activity-answers)
    ticket.js            activity-ticket verification (RS256 via kid, iss, aud, scope, exp with 60 s skew)
    activity-store.js    activities, answers and seen users in one JSON file (atomic writes)
    activity-admin.js    the composer's API (operator only)
  public/                the front end (plain HTML/CSS/JS, mobile first, light and dark)
    index.html, app.css
    js/bridge.js         wraps window.adera, AderaBridge.postMessage and _receive; validates every message
    js/lab.js            step runner, verdicts, results store (localStorage), report
    js/tests.js          THE test list (data + the steps' code)
    js/ui.js             screens: list, test, report, log drawer
    probe.html           the small page used by the origin-rule tests
    activities.html      the activities composer; js/composer.js is its code
    js/activity-cards.js the card rules (checker, variants, answer checks), shared by the backend and the composer
    js/activity-presets.js samples of the 8 types and the rule breakers
  seed.py                registers "Bridge Lab" through the real admin API (temporary ADMIN), idempotent
  tests/
    e2e_backend.py       backend side against the real stack (launch token, tamper, profile, notify, callbacks)
    unit.test.mjs        node:test tests of the front-end logic and the backend checks (run_unit.sh: node:22-alpine)
    stub-bridge.js       a FAKE window.adera + AderaBridge for the tests ONLY (never served to the phone)
    headless.mjs         real headless browser run (Playwright container): no bridge, a stub bridge, broken stubs
    run_unit.sh, run_headless.sh
  .local/                gitignored: config.json and the partner private key written by seed.py;
                         .local/data/activities.json is the activity store (mounted read-write)
```

## Ports and URLs

| What | URL | Why |
|---|---|---|
| Bridge Lab (entry origin) | `http://localhost:8095` | the registered `entryUrl` is `http://localhost:8095/?entry=1` |
| Second allowed origin | `http://localhost:8096` | same server on a second port, listed in `allowedOrigins` (test O02) |
| Foreign origin | `http://127.0.0.1:8095` | same server, but an origin that is NOT registered (tests O03, O04) |
| Callback receiver (inside the compose network) | `http://bridge-lab:8095/adera/events` | the app's DEV callback URL |
| Gateway, as the backend calls it | `http://apisix:9080` | partner API and `/.well-known/jwks.json` |
| Grafana (links in the backend log) | `http://127.0.0.1:3001` | `GRAFANA_URL` |

8095 and 8096 are free on the dev stack and on staging (staging publishes 9080, 8090, 8025, 8091, 9000).
Why `localhost`: the registry accepts an `entryUrl` only if it is `https://...` or `http://localhost...` /
`http://127.0.0.1...`, so a plain LAN address is refused. A phone reaches the laptop's `localhost` with
`adb reverse` (below), the same way it reaches the gateway.

## Run it (dev laptop)

The Adera stack must be running (`docker compose up -d` at the repo root). Then:

```bash
cd bridge-lab
python3 -I seed.py                       # once (idempotent): registers the app, writes .local/
docker compose up -d --build             # starts the bridge-lab container on the adera_default network
open http://localhost:8095/?entry=1      # in a desktop browser: works, but shows "bridge not injected"
```

`docker compose logs -f bridge-lab` shows the backend's own log. Stop it with `docker compose down` (inside
`bridge-lab/`; this compose file only knows the bridge-lab service, it never touches the Adera services).

## Register it (seed)

`seed.py` uses a **temporary ADMIN** (`tests/e2e/tempstaff.py`: a random `tempstaff-xxxx@adera.local` account that is
removed at exit; it never touches `admin@adera.local`) and the real admin API through the gateway to:

1. create the mini app `bridge-lab` ("Bridge Lab") if it does not exist, with a generated logo and a support email;
2. set `entryUrl` = `http://localhost:8095/?entry=1` and `allowedOrigins` = `http://localhost:8095`, `http://localhost:8096`;
3. grant **every** capability of `GET /admin/api/v1/capabilities` with a purpose sentence (en);
4. set the DEV environment: allowed caller addresses (the docker ranges) and the callback URL
   `http://bridge-lab:8095/adera/events`;
5. generate an RSA key pair in `.local/` (private half never leaves the laptop) and register the public half (DEV);
6. create two approved notification templates (`bridge-lab-inapp` IN_APP, `bridge-lab-direct` DIRECT);
7. set the app LIVE;
8. activities: `activity.post` is granted with the other capabilities (step 3); the activity settings are set through
   `PUT /admin/api/v1/apps/{appId}/activity-settings`: enabled, all 8 types, `feedUrl` = entry origin + `/adera/activities`,
   `answerUrl` = entry origin + `/adera/activity-answers`, maxHours 24, maxCards 10 (other values keep the registry's
   defaults). `--activity-base` (`BRIDGE_LAB_ACTIVITY_BASE`) changes the origin. A stack without activity settings gets a
   warning and the step is skipped. It also creates `.local/data/` (owned by uid 1000 when run as root);
9. write `.local/config.json` (app id, key id, template ids, capability labels and purposes, URLs, activity URLs).

Every step checks first and only changes what differs, so running it again is safe.
Options (or the environment variables in brackets): `--gateway` (`ADERA_GATEWAY`), `--entry-url` (`BRIDGE_LAB_ENTRY_URL`),
`--alt-origin` (`BRIDGE_LAB_ALT_ORIGIN`), `--callback-url` (`BRIDGE_LAB_CALLBACK_URL`), `--gateway-internal`; see Staging; `--revive`
(a KILLED app needs a SUPER_ADMIN to come back: uses a temporary SUPER_ADMIN for that one call).

## Open it from the super app

1. Run the seed and start the container (above).
2. Phone on USB (or an emulator): `adb reverse tcp:8095 tcp:8095 && adb reverse tcp:8096 tcp:8096`
   (plus whatever you already reverse for the gateway, usually `tcp:9080`).
3. In the super app, sign in as a test user (dev: `+251900000001` / `kebede`, "Demo Abebe") and open **Bridge Lab**
   from the catalog. The super app calls `POST /api/v1/me/apps/bridge-lab/launch` and must load the returned
   `url` = `http://localhost:8095/?entry=1&launch=<token>`.
4. Bridge Lab verifies the token on its backend at once and shows the user's pseudonymous id at the top.

If the super app cannot open mini apps yet, the page still loads in a normal browser: almost every test then ends in
**Not developed yet** with the exact thing the super app must build, which is the point.

## Reading results and logs

* **Home**: tests grouped by area, each with its status (Not run, Pass, Fail, Not developed yet, Skipped) and a progress
  count at the top. Filter by status.
* **A test**: goal, preconditions, numbered steps. An automatic step has a **Run step** button and shows
  *expected*, *actual* and a verdict for that step. A human step says what to do in the super app (in bold). At the end
  you mark the test **Pass / Fail / Not developed / Skip** and can add a note. Bridge Lab proposes a verdict from the
  steps; the human decides.
* **Not developed detection**: no `window.adera` -> the bridge is not injected; a method missing -> that method is not
  built; no answer within 10 s (or the step's own longer limit when a human must tap something) -> the super app did
  not answer; an answer that breaks the spec (no `"adera": 1`, id mismatch, unknown state, unknown error code) -> **Fail**.
  A "Not developed" verdict always shows **what the super app must do**, quoting the spec, with a link to the section.
* **Report**: results per group plus "What the super app still needs to build"; download as Markdown or JSON.
  Results live in `localStorage` (per origin); **Reset** clears them.
* **Log drawer** (bottom, always there), two tabs:
  * **Bridge**: every message page -> super app and super app -> page, with time, round trip in ms, pretty JSON, spec
    violations in red, unsolicited messages marked, filter by method, copy, download JSON.
  * **Backend**: a live stream (server-sent events) from the Bridge Lab backend: launch-token checks (claims, each
    check, why it was rejected), every signed partner call (method, path, signed headers without the signature, status,
    body, `X-Request-Id`, trace id, whether Adera's response signature verified) and every callback received (headers,
    signature result, body). With `GRAFANA_URL` set each call gets links to its trace (Tempo) and its logs (Loki).
    The backend keeps the last 500 entries per session in memory, so reopening shows the history. A session is keyed by
    the user alias (`sub`) of the verified launch token.

## Automated checks

What can be checked without the super app:

```bash
python3 -I bridge-lab/tests/e2e_backend.py    # backend against the real stack (container must be running)
bash bridge-lab/tests/run_unit.sh             # node:test in a node:22-alpine container: front-end logic with a stub
bash bridge-lab/tests/run_headless.sh         # Playwright: the real page with no bridge, then with a stub bridge
```

Results on 2026-11-21: **backend 30/30, unit 25/25, headless 58/58.** On 2026-12-13 (activities added): **unit 33/33**
(run with `node --test tests/unit.test.mjs` on Node 26; Docker was not running), backend and headless not re-run.
`e2e_backend.py` has a 12th section for activities that runs only when the stack answers `GET /api/v1/activity-sources`
(with `BRIDGE_LAB_OPERATOR_TOKEN` in its environment when the server has one).

`e2e_backend.py` signs in as Demo Abebe (password), gets a real launch token from
`POST /api/v1/me/apps/bridge-lab/launch`, has the Bridge Lab backend verify it (and tampered versions), makes signed
profile and notification calls through the backend, changes a consent through the user API and waits for the signed
`user.consent_changed` callback to arrive at the Bridge Lab receiver. It also checks the signed `notification.status`
callback, forged and duplicate callbacks, the DEV synthetic users, badly signed partner calls and the SSE log stream.
It changes only Demo Abebe's consents for Bridge Lab (name, in-app notifications) and leaves two Bridge Lab messages in his
inbox. The unit tests also check that this README lists exactly the app's tests and that every spec link exists.
Screenshots of the headless run go to `tests/out/` (gitignored).

Things to know while testing by hand:
* E07 (31 requests) also uses up the gateway's 30 dialog requests per minute for your address; wait a minute after it.
* N08 uses up the test user's 3 SMS for the day.
* SA05 (no network) needs the phone on Wi-Fi to the laptop: over USB with `adb reverse` it still reaches the laptop.
* SA02 (KILLED) last: `python3 -I bridge-lab/seed.py --revive` brings the app back.
* Restarting the container forgets the backend log and uploaded reports (results on the phone stay).
* `/api/sessions`, the logs and the report endpoints are not protected (a dev tool); personal data in the backend log is masked.
* Uploaded report: the Report screen's "Upload" shows two laptop URLs (`/api/report?s=...&format=md|json`), because phone
  WebViews often cannot save downloads.

## Activities

Design and contract: `docs/src/17-activities.html`. The super app asks Adera for its activity sources, gets one signed
**activity ticket** per app and calls each app's feed and answer URLs **directly**. Bridge Lab implements that mini-app side.

### Endpoints (called by the super app)

| Endpoint | What it does |
|---|---|
| `GET /adera/activities` | `Authorization: Bearer <ticket>`. Answers `200 {"cards": [...]}` with `ETag` and `Cache-Control: private, max-age=N` (`ACTIVITY_FEED_MAX_AGE`, default 60, changeable in the composer), `304` when `If-None-Match` matches, `401 invalid_ticket` for a bad ticket. `?delay=ms` (up to 20000) slows one call down. |
| `POST /adera/activity-answers` | `{"cardId", "version"?, "answer": {...}, "answerId", "answeredAt"}` (a top-level `value` / `values` / `stars` / `text` is accepted too). `200 {"card"}` with `answer` and `answeredText` filled; the same `answerId` again gives the same answer (not stored twice); `409 already_answered` (another answerId for an answered card); `410 expired` (expired, closed, deleted, or not offered to this user); `422 invalid_answer` (not what THIS user was offered, wrong shape, or a type without answers). |

**Ticket check** (`server/ticket.js`): RS256 with the key named by `kid` from Adera's JWKS (the same cache as launch tokens),
`iss` = `ADERA_ISSUER` (default `adera`, as launch tokens), `aud` = Bridge Lab's app id, `scope` = `activity`, `exp` not
passed (60 s clock skew), `sub` an alias; `iat`, the 600 s lifetime, `lim`, `lang` and `jti` are reported but not required.
`sub` is the user. Every call (ticket checks, cards served, what the super app should show or drop under the ticket's limits,
answers and their result) goes to the **Backend** log of that user's session, and to the composer's call list.

**What the feed serves.** The cards for that alias, newest first: audience "all", the alias in the list, or the alias's own
variant (per-user content, for example each user's own dropdown options; answers are checked against those). Each card carries
that user's answer if any. Bridge Lab is a test tool, so it serves cards **as stored**: rule breakers too, and more than
`maxCards`. A real partner would stop at `lim.maxCards` and never store a bad card. Normal cards leave the feed when they expire.

**Stored** in `.local/data/activities.json` (`BRIDGE_LAB_DATA_FILE`): activities, answers, the users Bridge Lab has seen
(launch tokens, tickets) and the test behaviour. Atomic writes (temporary file, fsync, rename); if the file cannot be written
everything works in memory and the composer says so in red. The list of recent calls is memory only.

### The composer (`/activities.html`, "Activities" in the top menu)

* **Endpoints and limits**: the feed and answer URLs, and the limits the checks use (from the last ticket seen, so the staff
  settings; else the seed values).
* **Test behaviour**: feed delay, feed answers 500/503, `max-age`, answers 503/500 (the phone must retry with the same
  answerId) or 409/410/422 (the phone must refresh), answer delay. **Back to normal** resets it.
* **Samples**: one click for a good card of each of the 8 types, a card that expires in 3 minutes, and a per-user dropdown
  (each seen user gets their own slots).
* **New activity**: any of the 8 types with English and Amharic text, image URL, expiry in hours and the type's fields;
  audience all users, a list of users (picked from those Bridge Lab has seen, or typed), or per-user variants (own options and
  title per user; "users not listed get the base card" optional). A live check says whether the super app would show it; a card
  with problems is refused unless "create even with problems" is ticked (it then becomes a rule breaker).
* **Rule breakers**: an unknown type (`pay`), a type staff unticked, expiry maxHours + 24 h and 31 days, 9 KB and
  maxCardBytes + 50 bytes, too many cards, invalid fields (3-option yes_no, duplicate values, long title, no expiry, http image,
  button to another site, bad id, 10 stars, maxLength 2000, wrong status step, min above max, an answered info card), an expired
  card and HTML in the text. Each says what the super app must do (hide it and report `type_not_allowed`, `expiry_too_long`,
  `too_large`, `over_max_cards` or `invalid_card`).
* **Activities**: per activity its status, whether the super app should show it (or the reason it must refuse it), who fetched
  it, **Next step** (status cards; the version grows), **Close** / **Reopen**, **Clear answers**, **Delete**, and the answers
  (user, answer, answered text, answerId, repeats, time). Refreshed every 2 s.
* **Preview feed** for any alias, and the latest **feed and answer calls**.

**Who may use it.** With `BRIDGE_LAB_OPERATOR_TOKEN` set, the composer's API (`/api/activities...`) needs that token (the
page asks once and keeps it in the browser's localStorage; the AC tests in the same browser use it too). Without it, only
requests to `localhost` / `127.0.0.1` that did not come through a proxy are allowed (a dev laptop, or a phone with
`adb reverse`). `GET /api/activities/mine` (this session's own calls and answers) and `POST /api/activities/selftest`
(bad tickets against the own feed) need no token.

## Payments

Bridge Lab's backend asks the signed-in user to pay, exactly like a mini app backend: `POST /v1/payments` signed with its
partner key (ADERA-SIG-1), `userAlias` = the user from the launch token. It shows the **paymentId**; the super app opens that
payment (`GET /api/v1/payments/{id}`, `POST .../checkout {method: "card"}` -> Stripe payment sheet with the `clientSecret`,
`POST .../confirm` when the sheet closes). The result is read with signed `GET /v1/payments/{id}`, and the `payment.succeeded` /
`payment.failed` callbacks arrive at the normal callback receiver (`/adera/events`, Backend log). Card data never touches Bridge Lab.

Setup (once, in the backoffice, as staff): Bridge Lab app -> Permissions: grant **pay.request**; Payment settings:
allowed currencies **USD only**, maximum **50000** (500.00 USD), no minimum. PY04 and PY05 rely on exactly these settings.
The server runs Stripe in **TEST mode** (`STRIPE_SECRET_KEY=sk_test_...` for payment-service): only Stripe test cards work, nothing
is charged. With no key payment-service uses its fake provider, which the phone cannot drive; use TEST mode for these tests.

Files: `server/payments.js` (backend: `POST /api/payments {mode: normal | wrong-currency | over-max}`, `GET /api/payments`,
`GET /api/payments/{id}`), `public/js/payments-tests.js` (the PY tests, added to the list after `tests.js`).

Test cards (Stripe test mode): `4242 4242 4242 4242` succeeds, `4000 0000 0000 0002` is declined, `4000 0025 0000 3155` asks for
3-D Secure; any future expiry, any CVC, any postcode. Apple Pay and Google Pay use the same PaymentIntent (no server change).

## Staging (157.245.133.250)

The server side (TLS proxy, image build, the staging compose entry) is done outside this folder. What Bridge Lab needs:

* **Public addresses** (https, through the proxy): `https://bridge-lab.157-245-133-250.sslip.io` -> port 8095 (entry
  origin), `https://bridge-lab-alt.157-245-133-250.sslip.io` -> port 8096 (second allowed origin),
  `https://bridge-lab-foreign.157-245-133-250.sslip.io` -> port 8095 (foreign origin, NOT registered).
* **Register it ON the server** (the temporary ADMIN needs the stack's local ports and `docker compose exec postgres` in the
  repository root; gateway default `http://127.0.0.1:9080`):
  ```bash
  cd /opt/adera && python3 -I bridge-lab/seed.py \
    --entry-url "https://bridge-lab.157-245-133-250.sslip.io/?entry=1" \
    --alt-origin https://bridge-lab-alt.157-245-133-250.sslip.io
  ```
  It writes `bridge-lab/.local/config.json` and `partner-dev.pem` there: mount `bridge-lab/.local` read-only at
  `/app/.local` (and optionally `docs/guides` at `/app/docs`) and restart the container after a seed run.
  The activity feed and answer URLs registered are `https://bridge-lab.157-245-133-250.sslip.io/adera/activities` and
  `.../adera/activity-answers` (the entry origin).
* **Activities on the server** (in the staging compose entry, outside this folder): mount `./bridge-lab/.local/data` read-write
  at `/app/data` and set `BRIDGE_LAB_DATA_FILE=/app/data/activities.json` (without it the activities live in memory only);
  set `BRIDGE_LAB_OPERATOR_TOKEN` to a long random value (from Infisical, never in the repository), otherwise the composer
  refuses every request that comes through the proxy; optionally mount `./docs/src` at `/app/docs-src` with
  `DOCS_SRC_DIR=/app/docs-src` for the Activities tests' spec links. The data folder must be writable by uid 1000 (`seed.py`
  run as root sets that).
* **Container environment on the server:**
  ```
  ADERA_BASE=http://apisix:9080
  ADERA_ENV=dev
  BRIDGE_LAB_CONFIG=/app/.local/config.json
  BRIDGE_LAB_PUBLIC_URL=https://bridge-lab.157-245-133-250.sslip.io
  BRIDGE_LAB_ALT_URL=https://bridge-lab-alt.157-245-133-250.sslip.io
  BRIDGE_LAB_FOREIGN_URL=https://bridge-lab-foreign.157-245-133-250.sslip.io
  ADERA_STORAGE_PREFIX=http://157.245.133.250:9000/adera-media/
  ADERA_STORAGE_INTERNAL=http://rustfs:9000
  GRAFANA_URL=            (empty: Grafana is only reachable through an SSH tunnel there; or the tunnel address)
  DOCS_DIR=/app/docs
  ```
  The container must be on the stack's network under the name `bridge-lab` (callback URL) and reach `apisix` and `rustfs`.
* **Callback URL** `http://bridge-lab:8095/adera/events` is accepted: the registry allows `http://` callback URLs on a DEV
  deployment (staging runs in dev mode), and notification-service delivers to a private address, plain http and port 8095
  only with `PARTNER_ALLOW_PRIVATE_CALLBACKS=true` (set in the tracked `.env`). Without that flag a callback must be
  `https://`, port 443 or 8443, a host resolving only to public addresses: then use
  `https://bridge-lab.157-245-133-250.sslip.io/adera/events` (`--callback-url`).
* **Images**: banner and logo links are signed plain-http RustFS links (`http://157.245.133.250:9000/...`); the https page
  loads them through `/lab/img?u=...`, which only serves URLs under `ADERA_STORAGE_PREFIX` and fetches them from
  `ADERA_STORAGE_INTERNAL` with the original Host header (the signature covers it). Nothing else in the front end loads plain http.

## Configuration

Environment of the container (all optional except what the seed writes to `.local/config.json`):

| Variable | Default | Meaning |
|---|---|---|
| `ADERA_BASE` | `http://apisix:9080` | gateway the backend calls (partner API, JWKS) |
| `ADERA_ENV` | `dev` | the `env` claim a launch token must carry |
| `ADERA_APP_ID`, `ADERA_KEY_ID`, `ADERA_PRIVATE_KEY_FILE` | from `.local/config.json` | the app and its partner key |
| `PORT`, `ALT_PORT` | `8095`, `8096` | the two listening ports |
| `BRIDGE_LAB_PUBLIC_URL` | `http://localhost:8095` | entry origin as the phone sees it |
| `BRIDGE_LAB_ALT_URL` | `http://localhost:8096` | the second allowed origin |
| `BRIDGE_LAB_FOREIGN_URL` | `http://127.0.0.1:8095` | an origin that is not registered |
| `CALLBACK_PATH` | `/adera/events` | where callbacks are received |
| `CALLBACK_MAX_SKEW_SECONDS` | `300` | callback timestamp tolerance |
| `GRAFANA_URL` | empty (compose sets `http://127.0.0.1:3001`) | links per trace id |
| `ADERA_STORAGE_PREFIX` | `http://127.0.0.1:9000/adera-media/` | comma-separated URL prefixes the `/lab/img` proxy may fetch |
| `ADERA_STORAGE_INTERNAL` | `http://rustfs:9000` | where the proxy connects (keeps the link's Host header); empty: fetch the link itself |
| `DOCS_URL` | `/docs` | where the spec links point (compose mounts `docs/guides` read-only there) |
| `DOCS_SRC_DIR`, `DOCS_SRC_URL` | `../docs/src`, `/docs-src` | the design pages (Activities tests link to `17-activities.html`) |
| `ADERA_ISSUER` | `adera` | the `iss` an activity ticket must carry (the same as launch tokens) |
| `ACTIVITY_FEED_PATH`, `ACTIVITY_ANSWER_PATH` | `/adera/activities`, `/adera/activity-answers` | the two activity endpoints |
| `ACTIVITY_FEED_MAX_AGE` | `60` | the feed's `Cache-Control: max-age` in seconds (the composer can override it) |
| `BRIDGE_LAB_DATA_FILE` | `.local/data/activities.json` | the activity store (compose: `/app/data/activities.json`, mounted read-write) |
| `BRIDGE_LAB_OPERATOR_TOKEN` | empty | the composer's token; empty: localhost only (no proxy) |

Callbacks carry no shared secret: they are verified with Adera's public key from the JWKS over
`ADERA-SIG-1\n<timestamp>\nPOST\n<path>\n<sha256(body) base64>`, timestamp within 300 s.

## Design

* **One container, no dependencies.** Node 22's `http`, `crypto` and `fetch`; nothing to `npm install`.
* **The bridge is wrapped, never replaced.** `js/bridge.js` wraps the four methods of `window.adera` (call, result,
  rejection, time), `window.AderaBridge.postMessage` (the raw request on the wire) and `window.adera._receive` (the
  raw answer), and re-wraps if the super app replaces them. Every message is validated against the spec: `"adera": 1`,
  id (string, at most 64), method, an answer's id matching a request, `ok` with `result` or `error {code, message}`,
  states and error codes from the spec's tables. Answers with an unknown id are logged as **unsolicited**.
  Raw tests (malformed messages) post straight to `AderaBridge` and read the answer from `_receive`.
* **Verdict per step**: `pass`, `fail`, `notdev`, `info`, `skip`. A test proposes Fail if any step failed,
  Not developed if any step is not developed, Pass if all passed; the human confirms.
* **Partner calls are made by the backend**, never by the page, and always for the alias of the verified launch token
  (only the DEV synthetic aliases `u_p_test_*` and an unknown-alias probe may be chosen freely). Each call sends a
  W3C `traceparent` so its trace id is known, and logs the `X-Request-Id`.
* **Personal data in logs** (phone, email) is masked in the backend log; the full value is only in the test step's
  "actual" on the phone.
* **Dialog steps** wait longer than 10 s (a human must tap) and show a countdown; everything else times out at 10 s.

## The full test list

151 tests in 15 groups. "Human" = a person must act in the super app or the backoffice; "auto" = Bridge Lab
checks it; "not specified" = the docs imply super-app behaviour that has no contract yet: the test records what
happens and says what the super app should do.

### Launch (12)
| Id | Test | Kind |
|---|---|---|
| L01 | Opened with a launch token in the URL (`?launch=` from `POST .../launch`) | auto |
| L02 | The registered entry URL is kept (path and its query `entry=1`, token appended with `&`) | auto |
| L03 | The backend verifies the token against the JWKS (RS256, kid, iss, aud, exp, env) | auto |
| L04 | The token is fresh: `exp - iat = 300`, issued just now, right environment | auto |
| L05 | No permission dialog appears when the app opens | human |
| L06 | The scopes in the token match the permission states | auto |
| L07 | Tampered and foreign tokens are rejected (signature, payload, `alg: none`, HS256, unknown kid, garbage, other app) | auto |
| L08 | An expired token is rejected (wait 5 minutes) | human + auto |
| L09 | A replayed token (same `jti`) is noticed | auto |
| L10 | Every opening gets a new token (close and reopen) | human + auto |
| L11 | The page receives no session token, user id or scopes from the super app | auto |
| L12 | Opening Bridge Lab while signed out: sign in first, then launch | human |

### Bridge basics (11)
| Id | Test | Kind |
|---|---|---|
| B01 | `window.adera` is injected | auto |
| B02 | The four methods exist and return Promises | auto |
| B03 | Transport: the `AderaBridge` channel and `window.adera._receive` (or the web `postMessage`) | auto |
| B04 | Request messages follow the format (`adera: 1`, id at most 64, method, params) | auto |
| B05 | Answer messages follow the format (same id, `ok` + `result` or `error {code, message}`) | auto |
| B06 | Parallel calls are matched by id | auto |
| B07 | The bridge is still there after a reload | human + auto |
| B08 | The bridge is still there after same-origin navigation | auto |
| B09 | Unsolicited messages from the super app are logged and checked | auto |
| B10 | `getPermission` never shows a dialog (all capabilities) | auto + human |
| B11 | Web-hosted super app (iframe + `postMessage`): how `window.adera` gets there | not specified |

### Permissions (12)
| Id | Test | Kind |
|---|---|---|
| P01 | `user.basic` is granted with no dialog | auto + human |
| P02 | `getPermission` says `not_asked` before the first ask | auto |
| P03 | Ask, **Allow** -> `granted` (`user.full_name`); backend sees the name; callback GRANTED | human + auto |
| P04 | The dialog shows Adera's approved label and purpose verbatim | human |
| P05 | Ask, **Deny** -> `denied` (`user.contact`); backend 403 `consent_required` DENIED; callback | human + auto |
| P06 | Ask again after a denial (dialog shown once more), **Deny** -> `blocked`; callback BLOCKED | human + auto |
| P07 | `blocked` answers at once with no dialog | auto + human |
| P08 | The server decides: a switch changed in the menu is seen at once (no cache) | human + auto |
| P09 | `not_available` for a capability the app was not granted | auto |
| P10 | Staff remove a grant while the app is open -> `not_available` | human (staff) + auto |
| P11 | The backend sees the same consent (profile `granted` = page's granted `user.*`) | auto |
| P12 | One permission per call (no batch method, an array is `invalid_params`) | auto |

### Settings sheet (9)
| Id | Test | Kind |
|---|---|---|
| S01 | `openPermissionSettings()` opens the sheet and resolves `{"permissions": {...}}` on close | human + auto |
| S02 | The sheet lists exactly the app's granted capabilities | human + auto |
| S03 | Unblock only from the menu: blocked -> switch on -> `granted` without a dialog | human + auto |
| S04 | Switch off in the sheet -> `denied`, and the dialog may be shown again | human + auto |
| S05 | `user.basic` has no switch of its own (Disconnect instead) | human |
| S06 | The sheet opened from the super app's menu (not by the page); the page re-checks | human + auto |
| S07 | Disconnect: everything DENIED, `user.disconnected` callback, profile refused | human + auto |
| S08 | Reopening after Disconnect reconnects `user.basic` | human + auto |
| S09 | The super app's settings screen lists Bridge Lab and what it can see | human |

### Location (8)
| Id | Test | Kind |
|---|---|---|
| LO01 | `getLocation()` before consent -> `not_asked`, no dialog | auto + human |
| LO02 | Fine location after consent: `{state: "granted", location: {latitude, longitude, accuracyMeters, at}}` | human + auto |
| LO03 | Coarse location gives a place (`countryCode`, `region`, `city`), never coordinates | human + auto |
| LO04 | `precision: "coarse"` without `location.coarse` consent -> not granted | auto |
| LO05 | Phone permission off -> `denied`/`blocked` without saying which | human + auto |
| LO06 | Our consent switched off -> no reading (checked on the server) | human + auto |
| LO07 | Location services off on the phone | not specified |
| LO08 | Unknown options (`{precision: "exact"}`) | not specified |

### Profile (backend, signed) (8)
| Id | Test | Kind |
|---|---|---|
| PR01 | Profile with only `user.basic` -> 200, `alias` = `sub` | auto |
| PR02 | Adera's response signature verifies (ADERA-SIG-1-RESPONSE) | auto |
| PR03 | `?fields=` for a permission not allowed -> 403 `consent_required` with the page's state | auto |
| PR04 | Full name after the user allowed it | human + auto |
| PR05 | Contact and address after the user allowed them | human + auto |
| PR06 | DEV synthetic users `u_p_test_ok / noconsent / denied / blocked / unreachable` | auto |
| PR07 | Unknown alias -> 422 `user_unreachable` | auto |
| PR08 | Bad partner signatures refused (`invalid_signature`, `stale_timestamp`, `unknown_key`, `missing_signature`) | auto |

### Notifications (9)
| Id | Test | Kind |
|---|---|---|
| N01 | Bridge Lab's approved templates (`GET /v1/templates`) | auto |
| N02 | Default deny: an in-app message before `notify.inapp` is allowed -> 403 `consent_required` | auto |
| N03 | In-app message after the page asked for `notify.inapp` -> 202, SENT, visible in the bell | human + auto |
| N04 | SMS after `notify.sms` was allowed -> 202 channel SMS (dev SMS page) | human + auto |
| N05 | SMS refused -> 403, no fallback to email | human + auto |
| N06 | Muting SMS in the super app is a consent change (callback, 403) | human + auto |
| N07 | Idempotency on `externalId` (replay 200, changed 409) | auto |
| N08 | Daily SMS quota -> 429 `quota_exceeded` `max_per_user_per_day` | auto |
| N09 | Final status callback `notification.status`, signed | auto |

### Callbacks (6)
| Id | Test | Kind |
|---|---|---|
| C01 | The receiver refuses forged callbacks (self-test) | auto |
| C02 | `user.consent_changed` arrives after a change | human + auto |
| C03 | Every callback received verifies against the JWKS | auto |
| C04 | Duplicate deliveries are ignored (`Idempotency-Key`) | auto |
| C05 | `user.disconnected` lists everything taken back | auto (after S07) |
| C06 | Events are ordered by `at` (late events allowed) | auto |

### Deep links (6)
| Id | Test | Kind |
|---|---|---|
| D01 | Where was I opened? (path, query, hash) | auto |
| D02 | Banner (MINI_APP) with a route opens Bridge Lab at that route | human (staff) + auto |
| D03 | Banner with no route opens the home | human (staff) + auto |
| D04 | A route with a query string keeps both queries | human (staff) + auto |
| D05 | Notification with a deep link (`data`) opens Bridge Lab at the route | human + not specified |
| D06 | Push notification tap | not testable in dev (fake push) |

### Session and app state (9)
| Id | Test | Kind |
|---|---|---|
| SA01 | App paused while open -> `app_not_live` | human (staff) + auto |
| SA02 | App killed while open -> `app_not_live` (do last; reviving needs a SUPER_ADMIN) | human (staff) + auto |
| SA03 | Session expired -> `session_expired`, sign in again, retry | human + auto |
| SA04 | Account suspended -> `account_not_active` | human (staff) + auto |
| SA05 | No network -> `service_unavailable` | human + auto |
| SA06 | App sent to the background and back: the bridge still answers | human + auto |
| SA07 | Reload after the launch token expired | not specified |
| SA08 | Back button inside the mini app | not specified |
| SA09 | Language and theme handed to the mini app | not specified |

### Bridge error codes (9)
| Id | Test | Kind |
|---|---|---|
| E01 | `invalid_message`: not JSON, an array, no `adera: 1`, no id, id over 64, params over 1 KB | auto |
| E02 | `unknown_method` | auto |
| E03 | `invalid_params` (a capability that is not a key) | auto |
| E04 | `busy`: a second request while a dialog is open | human + auto |
| E05 | `dialog_dismissed`: the dialog closed with Back | human + auto |
| E06 | `prompt_expired`: answered after 5 minutes | human + auto |
| E07 | `too_many_requests`: 31 calls in a minute | auto |
| E08 | Every error has a known code and a message, and no personal data | auto |
| E09 | `internal_error` (cannot be provoked from the page) | skip |

### Origin rule (5)
| Id | Test | Kind |
|---|---|---|
| O01 | The bridge is present on the registered origin | auto |
| O02 | The bridge is present on another `allowedOrigins` origin | human + auto (probe page) |
| O03 | No bridge after navigating to a foreign origin | human + auto (probe page) |
| O04 | A foreign iframe gets no bridge and no answer | auto |
| O05 | External links open outside the mini app | not specified |

### Banners (12)
The **Banners** screen (top menu) fetches `GET /api/v1/banners` per placement and category through the Bridge Lab backend
(logged in the Backend log), renders each banner (title and subtitle in the chosen language with English fallback, the
image size that fits the screen, the linked app, the action type and target, field problems in red) and, on tap, shows what
the super app should do for that action type. Images go through the backend's `/lab/img` proxy (see Configuration).

| Id | Test | Kind |
|---|---|---|
| BN01 | The banner list loads for every placement (200, Cache-Control max-age=60) | auto + human |
| BN02 | Every banner has the documented fields (title.en, action type and target, three image sizes) | auto |
| BN03 | Only live banners appear, highest priority first; a paused banner disappears | auto + human (staff) |
| BN04 | Image sizes: small 480, medium 960, large 1600 JPEGs; the app picks a fitting one | auto + human |
| BN05 | Title in the user's language, English as fallback | auto + human |
| BN06 | Category filter, limit and bad values (400 validation_failed) | auto |
| BN07 | Tap a MINI_APP banner: Bridge Lab opens at its route (deep link) | human (staff) + auto |
| BN08 | Tap an INTERNAL banner: a super-app screen opens | human |
| BN09 | Tap an EXTERNAL banner: the page opens in a browser | auto + human |
| BN10 | A NONE banner is not tappable | human |
| BN11 | Banners of a paused mini app disappear | human (staff) + auto |
| BN12 | Images load without mixed content (proxy serves real images, refuses others; links under the storage prefix) | auto |

### Activities (29)
Bridge Lab's backend is the mini app's activity feed and answer endpoint (see [Activities](#activities)). Most tests create
their cards through the composer's API (on a laptop's `localhost` nothing is needed; elsewhere enter the operator token once on
`/activities.html` in the same browser), send you to the super app's **Activity** tab, then read what the super app did with
your feed and answers. Spec: `docs/src/17-activities.html`.

| Id | Test | Kind |
|---|---|---|
| AC00 | Quick start: every card type is already on your Activity tab (one tap sends a fresh set) | human + auto |
| AC01 | The super app fetches Bridge Lab's feed with an activity ticket | human + auto |
| AC02 | The ticket: RS256, aud = Bridge Lab, scope activity, 10 minutes, limits | auto + human |
| AC03 | Bridge Lab's feed refuses bad tickets (self-test) | auto |
| AC04 | info card: title, body, image and a button that opens Bridge Lab | human + auto |
| AC05 | yes_no card: two buttons, answer `{"value"}` | human + auto |
| AC06 | choice card: 2 to 6 buttons | human + auto |
| AC07 | dropdown card: list, placeholder, submit label | human + auto |
| AC08 | multi_choice card: choose 1 to 3 | human + auto |
| AC09 | rating card: stars and a comment | human + auto |
| AC10 | text card: free text, max length | human + auto |
| AC11 | status card: steps, moved by the partner | human + auto |
| AC12 | An answered card leaves "Needs you" at once and stays out | human + auto |
| AC13 | Cached cards show at once while the feed refreshes (feed delay 5 s) | human + auto |
| AC14 | A slow (8 s) or failing (503) feed does not block the tab | human + auto |
| AC15 | ETag and max-age: the phone asks little (If-None-Match, 304) | human + auto |
| AC16 | Unapproved types are hidden (`pay`, and a type staff unticked) | human (staff) + auto |
| AC17 | Expiry longer than maxHours is hidden | human + auto |
| AC18 | Cards bigger than maxCardBytes are hidden | human + auto |
| AC19 | Cards with invalid fields are hidden; text is never HTML | human + auto |
| AC20 | At most maxCards cards per app | human + auto |
| AC21 | Expired cards disappear without a new fetch | human + auto |
| AC22 | A closed activity disappears at the next fetch | human + auto |
| AC23 | The app's kill switch removes its cards | human (staff) + auto |
| AC24 | The global kill switch empties the tab | human (SUPER_ADMIN) |
| AC25 | Consent off removes the cards | human + auto |
| AC26 | Per-user variants: two users see different options | human (two users) + auto |
| AC27 | An answer that fails is retried with the same answerId | human + auto |
| AC28 | The partner refuses an answer (409, 410, 422) | human + auto |
| AC29 | Report a card | human (staff) |

### Payments (6)
The super app opens a payment Bridge Lab's backend created and pays in the Stripe sheet (see [Payments](#payments)).

| Id | Test | Kind |
|---|---|---|
| PY01 | Card payment succeeds (4242 4242 4242 4242): shown with app, description, amount; SUCCEEDED | human + auto |
| PY02 | A declined card (4000 0000 0000 0002): decline shown, FAILED, payment.failed callback | human + auto |
| PY03 | 3-D Secure (4000 0025 0000 3155): bank screen in the app, then SUCCEEDED | human + auto |
| PY04 | A currency the app may not take (ETB) is refused: 400 currency_not_allowed | auto |
| PY05 | More than the app's maximum (500.01 USD) is refused: 400 amount_above_maximum | auto |
| PY06 | The app's backend receives a signed payment.succeeded (all fields, Idempotency-Key) | auto |
