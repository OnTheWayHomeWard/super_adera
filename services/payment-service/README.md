# payment-service

Spring Boot 4.1 · Java 21 · Maven · Postgres (Flyway, JdbcClient) · Stripe (stripe-java) · its own independent project.

Card payments for mini apps, the money ledger, balances per app and currency (USD, ETB), holding period, fees, payout
accounts and withdrawals. Contract: the partner platform contract (paths, JSON shapes, role table, ledger rules).

```
mini app backend --ADERA-SIG-1--> POST /v1/payments ----------------------> payment CREATED
super app user  -----------------> GET /api/v1/payments/{id}, POST checkout -> Stripe PaymentIntent (card; Apple/Google Pay are cards)
                 payment sheet  --> Stripe                                    POST confirm / webhook / reconcile job re-read the intent
                                                                              SUCCEEDED -> ledger + payment.succeeded callback (outbox)
partner portal  --forward-auth--> /partner/api/v1/money/*  (summary, transactions, statement, CSV, payout accounts, withdrawals)
backoffice      --forward-auth--> /admin/api/v1/{money,payments,withdrawals,payout-accounts,banks,payment-settings}
```

## Who checks what

| Path | Trust |
|---|---|
| `/v1/**` | ADERA-SIG-1, verified by notification-service (`POST /internal/partner-signatures/verify`, the same checks as `/v1/notifications`: skew, partner key, environment, app usable here, allowed server IP). Answers are signed with Adera's key (`/internal/partner-signatures/sign-response`). Plus capability `pay.request`. |
| `/api/**` | gateway secret + `X-User-Id`. A payment is visible only to the user the mini app named (`userAlias` resolved by user-service); others get 404. |
| `/partner/api/**` | gateway secret + `X-Partner-User-Id` + `X-Partner-Id`; roles from partner-service `GET /internal/partner-access/{memberId}` (cached 30 s). Read money: OWNER MANAGER FINANCE VIEWER; withdraw: OWNER FINANCE (KYC VERIFIED); payout accounts: the owner. |
| `/admin/api/**` | gateway secret + `X-Staff-Id`/`X-Staff-Role`. VIEWER reads, ADMIN decides, SUPER_ADMIN for the kill switch and (dev only) release-now. Every change is written to the central audit log (registry `/internal/audit`); if that fails the change is rolled back. |
| `/webhooks/stripe` | `Stripe-Signature` checked with `STRIPE_WEBHOOK_SECRET` (refused while it is empty). The event only triggers a re-read from Stripe. |
| `/dev/fake-stripe/**` | `PAYMENT_DEV_ENDPOINTS=true`, DEV and the fake provider only (404 otherwise). Never routed by the gateway. |

## Ledger

Double entry, append-only (database triggers refuse UPDATE/DELETE/TRUNCATE and an unbalanced journal at commit), minor units,
accounts per (app, currency): `APP_PENDING`, `APP_AVAILABLE`, `APP_RESERVED`, `APP_PAID_OUT`; per currency: `PROVIDER_CLEARING`,
`ADERA_FEES`. A row lock on the app's accounts serialises withdrawals; a CHECK keeps app balances >= 0.

| Event | Entries |
|---|---|
| payment succeeded | D clearing gross · C pending net · C fees fee (fee = bps of gross, half up; bps fixed when the payment is created) |
| holding period over (daily job `PAYMENT_RELEASE_CRON` + on every balance read) | D pending · C available |
| withdrawal requested | D available · C reserved |
| rejected / cancelled / Stripe transfer failed | D reserved · C available |
| paid (Stripe transfer, or staff mark-paid for ETB) | D reserved · C paid out |

`GET /admin/api/v1/money/ledger-check` recomputes every balance from the entries. Removing a throw-away test app from the dev stack
(tests/e2e/payments.py does) needs `SET adera.ledger_purge = 'on'` in that session, and afterwards the shared per-currency accounts
(clearing, fees) must be recomputed from their entries (the script's `RECOMPUTE_SYSTEM`). Never on real data.

## Statuses

Payment: `CREATED -> REQUIRES_ACTION | PROCESSING -> SUCCEEDED | FAILED`, `EXPIRED` after `PAYMENT_TTL_MINUTES` (30). A decline
reported by a webhook only records the error (the user may try another card in the sheet); it becomes FAILED when the super
app calls confirm. Stripe saying `succeeded` always wins (money taken is never lost).

Withdrawal: `REQUESTED -> CANCELLED (partner) | REJECTED (staff) | APPROVED (ETB bank; then mark-paid -> PAID) | PAID / FAILED
(USD to a Stripe Connect account: the transfer runs at approval)`. Payout account: `PENDING_APPROVAL | NEEDS_STRIPE_ONBOARDING
-> APPROVED | REJECTED`, `DISABLED` when deleted; a partner's second account for a currency is usable 48 h after approval.

## Configuration

| Variable | Meaning |
|---|---|
| `STRIPE_SECRET_KEY` | Empty: the **fake provider** (in memory, nothing leaves the machine, DEV only; the startup log says `FAKE card provider`). `sk_test_...`: Stripe TEST mode. Live keys are refused unless `PAYMENT_ALLOW_LIVE_KEYS=true`. |
| `STRIPE_WEBHOOK_SECRET` | `whsec_...` of the webhook endpoint registered in Stripe. Empty: webhooks are refused (confirm and the reconcile job still work). |
| `STRIPE_PUBLISHABLE_KEY` | Returned by checkout for the payment sheet (may be empty: the app then uses its own). |
| `STRIPE_CONNECT_COUNTRY` | Country of new Connect Express accounts (default US). |
| `PAYMENT_PORTAL_URL` | Partner portal address for Stripe onboarding return/refresh links (default `http://127.0.0.1:9080/partners`). |
| `PAYMENT_DEV_ENDPOINTS`, `PAYMENT_TTL_MINUTES`, `PAYMENT_CHANGED_ACCOUNT_WAIT_HOURS`, `PAYMENT_RELEASE_CRON`, `PAYMENT_WORKERS_ENABLED` | see `application.yml` |
| `ADERA_ENV`, `GATEWAY_SECRET`, `INTERNAL_API_SECRET`, `*_URL`, `DB_*` | as in the other services |

Secrets never go into tracked files. Locally, docker compose reads `deploy/local/payment-secrets.env` (gitignored), e.g. a
`STRIPE_SECRET_KEY=sk_test_...`; on staging `deploy/staging/payment-secrets.env` (server only). Running outside compose:
put the variables in `services/payment-service/local.env` (gitignored) and `set -a; . ./local.env; set +a` first.

Fake provider test cards (`POST /dev/fake-stripe/payment-intents/{id}/confirm {"paymentMethod": ...}`), the same as Stripe
test mode: `pm_card_visa`/`4242424242424242` succeeds, `4000000000000002` is declined, `4000002500003155` needs 3-D Secure
(then `/authenticate {"pass": true}`). Connect accounts count as onboarded once a link was created.

## Stripe webhook (staging/production)

In the Stripe dashboard (TEST mode first): Developers -> Webhooks -> Add endpoint `https://<public host>/webhooks/stripe`,
events `payment_intent.succeeded`, `payment_intent.payment_failed`, `payment_intent.processing`, `payment_intent.requires_action`,
`payment_intent.canceled`, and with "Listen to events on Connected accounts" `account.updated`. Copy the signing secret into
`STRIPE_WEBHOOK_SECRET`. Locally: `stripe listen --forward-to 127.0.0.1:9080/webhooks/stripe` prints a `whsec_` to use.

## Build, test, run

```bash
JAVA_HOME=/usr/lib/jvm/java-21-openjdk ./mvnw verify   # unit + integration tests (Testcontainers Postgres; Stripe mocked or fake)
docker compose up -d --build payment-service           # from the repo root; host port 127.0.0.1:8089
python3 -I tests/e2e/payments.py                       # end to end through the gateway
```
