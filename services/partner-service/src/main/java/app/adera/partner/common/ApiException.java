package app.adera.partner.common;

import java.util.Map;

/** An error with a fixed HTTP status, a machine code ({"error": code}) and, for validation, one message per field. */
public class ApiException extends RuntimeException {

	private final int status;
	private final String code;
	private final Map<String, ?> fields;

	public ApiException(int status, String code, Map<String, ?> fields) {
		super(code);
		this.status = status;
		this.code = code;
		this.fields = fields;
	}

	public ApiException(int status, String code) {
		this(status, code, null);
	}

	public static ApiException validation(Map<String, String> fields) {
		return new ApiException(400, "validation_failed", fields);
	}

	public static ApiException validation(String field, String message) {
		return validation(Map.of(field, message));
	}

	public static ApiException notFound() {
		return new ApiException(404, "not_found");
	}

	public static ApiException forbidden(String code) {
		return new ApiException(403, code);
	}

	public static ApiException conflict(String code) {
		return new ApiException(409, code);
	}

	public int status() {
		return status;
	}

	public String code() {
		return code;
	}

	public Map<String, ?> fields() {
		return fields;
	}

}
