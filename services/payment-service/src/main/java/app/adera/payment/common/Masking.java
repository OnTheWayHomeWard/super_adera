package app.adera.payment.common;

/** Account numbers are shown to partners as the last four digits only. */
public final class Masking {

	private Masking() {
	}

	public static String account(String number) {
		if (number == null || number.isEmpty()) {
			return null;
		}
		String digits = number.replaceAll("\\s", "");
		return "****" + (digits.length() <= 4 ? digits : digits.substring(digits.length() - 4));
	}

}
