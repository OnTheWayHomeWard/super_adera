package app.adera.partner.common;

import java.util.LinkedHashMap;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotAcceptableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/** One error shape for the whole API: {@code {"error": "<code>", "fields": {...}}}. */
@RestControllerAdvice
public class ApiExceptionHandler {

	private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

	@ExceptionHandler(ApiException.class)
	ResponseEntity<Map<String, Object>> api(ApiException e) {
		return body(HttpStatus.valueOf(e.status()), e.code(), e.fields());
	}

	@ExceptionHandler({ HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class })
	ResponseEntity<Map<String, Object>> unreadable(Exception e) {
		return body(HttpStatus.BAD_REQUEST, "invalid_request", null);
	}

	@ExceptionHandler(MissingRequestHeaderException.class)
	ResponseEntity<Map<String, Object>> missingHeader(MissingRequestHeaderException e) {
		return body(HttpStatus.UNAUTHORIZED, "unauthorized", null);
	}

	@ExceptionHandler(MissingServletRequestParameterException.class)
	ResponseEntity<Map<String, Object>> missingParameter(MissingServletRequestParameterException e) {
		return body(HttpStatus.BAD_REQUEST, "validation_failed", Map.of(e.getParameterName(), "is required"));
	}

	@ExceptionHandler(MissingServletRequestPartException.class)
	ResponseEntity<Map<String, Object>> missingPart(MissingServletRequestPartException e) {
		return body(HttpStatus.BAD_REQUEST, "validation_failed", Map.of(e.getRequestPartName(), "is required"));
	}

	@ExceptionHandler(MaxUploadSizeExceededException.class)
	ResponseEntity<Map<String, Object>> tooLarge(Exception e) {
		return body(HttpStatus.PAYLOAD_TOO_LARGE, "file_too_large", null);
	}

	@ExceptionHandler(MultipartException.class)
	ResponseEntity<Map<String, Object>> notMultipart(MultipartException e) {
		return body(HttpStatus.BAD_REQUEST, "validation_failed", Map.of("file", "send the file as multipart/form-data (field 'file')"));
	}

	@ExceptionHandler(DataIntegrityViolationException.class)
	ResponseEntity<Map<String, Object>> integrity(DataIntegrityViolationException e) {
		log.warn("data integrity violation: {}", e.getMostSpecificCause().getMessage());
		return body(HttpStatus.CONFLICT, "conflict", null);
	}

	@ExceptionHandler(HttpRequestMethodNotSupportedException.class)
	ResponseEntity<Map<String, Object>> methodNotAllowed(HttpRequestMethodNotSupportedException e) {
		return body(HttpStatus.METHOD_NOT_ALLOWED, "method_not_allowed", null);
	}

	@ExceptionHandler(HttpMediaTypeNotSupportedException.class)
	ResponseEntity<Map<String, Object>> unsupportedMediaType(HttpMediaTypeNotSupportedException e) {
		return body(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "unsupported_media_type", null);
	}

	@ExceptionHandler(HttpMediaTypeNotAcceptableException.class)
	ResponseEntity<Map<String, Object>> notAcceptable(HttpMediaTypeNotAcceptableException e) {
		return ResponseEntity.status(HttpStatus.NOT_ACCEPTABLE).contentType(MediaType.APPLICATION_JSON).body(Map.of("error", "not_acceptable"));
	}

	@ExceptionHandler({ NoResourceFoundException.class, NoHandlerFoundException.class })
	ResponseEntity<Map<String, Object>> unknownRoute(Exception e) {
		return body(HttpStatus.NOT_FOUND, "not_found", null);
	}

	private static ResponseEntity<Map<String, Object>> body(HttpStatus status, String error, Map<String, ?> fields) {
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("error", error);
		if (fields != null) {
			out.put("fields", fields);
		}
		return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON).body(out);
	}

}
