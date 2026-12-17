-- Stripe connected accounts are created with Accounts v2 (recipient configuration). What decides whether we can send money to one
-- is Stripe's status of configuration.recipient.capabilities.stripe_balance.stripe_transfers (active, pending, restricted,
-- unsupported); stripe_payouts_enabled now mirrors .payouts = active (Stripe can pay the partner's bank), and
-- stripe_details_submitted means Stripe no longer waits for information from the partner.
ALTER TABLE payout_account ADD COLUMN stripe_transfers_status VARCHAR(20);
