package app.adera.payment.common;

import java.util.List;

/**
 * RFC 4180 CSV with spreadsheet-formula protection: a cell that starts with = + - @ (or tab / carriage return) is prefixed with
 * a quote so Excel or Sheets never runs it as a formula (orderRef and notes come from partners and users).
 */
public final class Csv {

	private Csv() {
	}

	public static String row(List<?> cells) {
		StringBuilder sb = new StringBuilder();
		for (int i = 0; i < cells.size(); i++) {
			if (i > 0) {
				sb.append(',');
			}
			sb.append(cell(cells.get(i)));
		}
		return sb.append("\r\n").toString();
	}

	static String cell(Object value) {
		if (value == null) {
			return "";
		}
		String s = String.valueOf(value);
		if (!(value instanceof Number) && !s.isEmpty() && "=+-@\t\r".indexOf(s.charAt(0)) >= 0) {
			s = "'" + s;
		}
		if (s.contains(",") || s.contains("\"") || s.contains("\n") || s.contains("\r")) {
			s = "\"" + s.replace("\"", "\"\"") + "\"";
		}
		return s;
	}

	/** 12345 cents -> "123.45" (both currencies have two decimals). */
	public static String money(Long minor) {
		if (minor == null) {
			return "";
		}
		java.math.BigDecimal v = java.math.BigDecimal.valueOf(minor, 2);
		return v.toPlainString();
	}

}
