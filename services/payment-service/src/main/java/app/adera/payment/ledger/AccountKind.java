package app.adera.payment.ledger;

/**
 * The ledger's accounts. App accounts exist per (app, currency); system accounts per currency. {@code normalSide} is the side that
 * increases the balance: D for what we hold (clearing), C for what we owe an app or earned (fees).
 */
public enum AccountKind {

	APP_PENDING('C', true), APP_AVAILABLE('C', true), APP_RESERVED('C', true), APP_PAID_OUT('C', true),
	PROVIDER_CLEARING('D', false), ADERA_FEES('C', false);

	private final char normalSide;
	private final boolean perApp;

	AccountKind(char normalSide, boolean perApp) {
		this.normalSide = normalSide;
		this.perApp = perApp;
	}

	public char normalSide() {
		return normalSide;
	}

	public boolean perApp() {
		return perApp;
	}

}
