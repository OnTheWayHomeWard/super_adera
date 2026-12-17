package app.adera.payment.payout;

import java.util.UUID;

/**
 * Published (inside the transaction) when one of a partner's payout accounts became approved: staff approved a bank account, or
 * Stripe activated transfers to a connected account. After the commit, the money the partner's apps hold in that currency is
 * paid out automatically.
 */
public record PayoutAccountActivated(UUID partnerId, String currency, UUID payoutAccountId) {
}
