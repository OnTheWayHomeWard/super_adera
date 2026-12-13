package app.adera.payment.common;

/** Another service we depend on did not answer usefully: the caller gets 503 and may retry. */
public class UpstreamUnavailableException extends RuntimeException {

	public UpstreamUnavailableException(String message, Throwable cause) {
		super(message, cause);
	}

}
