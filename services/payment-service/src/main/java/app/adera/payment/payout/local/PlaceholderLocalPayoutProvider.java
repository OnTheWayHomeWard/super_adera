package app.adera.payment.payout.local;

/**
 * LOCAL_PAYOUT_PROVIDER=placeholder: no local provider is connected yet (the owner's decision of 2026-12-17). Every ETB payout is
 * created as PENDING_MANUAL: it shows in the backoffice withdrawals queue with the bank account to pay; staff pay it by hand and mark
 * it paid with the bank's reference (or reject it, which puts the money back in the app's balance).
 */
public class PlaceholderLocalPayoutProvider implements LocalPayoutProvider {

	@Override
	public String name() {
		return "placeholder";
	}

	@Override
	public Result initiate(Payout payout) {
		return Result.manual();
	}

	@Override
	public Result status(String reference) {
		return Result.manual();
	}

}
