package app.adera.partner.storage;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** Tests: documents kept in memory (adera.partner.storage.type=memory). */
@Component
@ConditionalOnProperty(prefix = "adera.partner.storage", name = "type", havingValue = "memory")
public class InMemoryDocumentStorage implements DocumentStorage {

	public final Map<String, byte[]> objects = new ConcurrentHashMap<>();

	@Override
	public void put(String key, byte[] bytes, String contentType) {
		objects.put(key, bytes);
	}

	@Override
	public void delete(String key) {
		objects.remove(key);
	}

	@Override
	public String presignedDownloadUrl(String key, String fileName, Duration validFor) {
		return "http://storage.test/" + key + "?name=" + fileName + "&ttl=" + validFor.toSeconds();
	}

}
