package app.adera.payment.common;

import java.util.LinkedHashMap;
import java.util.Map;

/** An error with an HTTP status and a machine-readable code, returned as {@code {"error": code, ...details}}. */
public class ApiException extends RuntimeException {

	private final int status;
	private final String code;
	private final Map<String, Object> details;

	public ApiException(int status, String code, Map<String, Object> details) {
		super(code);
		this.status = status;
		this.code = code;
		this.details = details == null ? Map.of() : details;
	}

	public ApiException(int status, String code) {
		this(status, code, Map.of());
	}

	public static ApiException validation(Map<String, String> fields) {
		return withFields(400, "validation_failed", fields);
	}

	public static ApiException validation(String field, String message) {
		return validation(Map.of(field, message));
	}

	/** Any error code that names the offending fields, e.g. 400 currency_not_allowed {fields: {currency: ...}}. */
	public static ApiException withFields(int status, String code, Map<String, String> fields) {
		Map<String, Object> d = new LinkedHashMap<>();
		d.put("fields", fields);
		return new ApiException(status, code, d);
	}

	public static ApiException notFound() {
		return new ApiException(404, "not_found");
	}

	public int status() {
		return status;
	}

	public String code() {
		return code;
	}

	public Map<String, Object> details() {
		return details;
	}

}
