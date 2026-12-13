package app.adera.partner.storage;

import java.time.Duration;
import java.util.UUID;

/** Where KYC documents live: a PRIVATE bucket in RustFS (an in-memory fake in tests). Files leave only as short presigned links. */
public interface DocumentStorage {

	/** partners/{partner id}/documents/{document id}/{file id}.{ext} */
	static String key(UUID partnerId, UUID documentId, UUID fileId, String extension) {
		return "partners/" + partnerId + "/documents/" + documentId + "/" + fileId + "." + extension;
	}

	void put(String key, byte[] bytes, String contentType);

	/** Best effort: a missing object is not an error. */
	void delete(String key);

	/** A time-limited download link; the browser saves the file under {@code fileName}. */
	String presignedDownloadUrl(String key, String fileName, Duration validFor);

}
