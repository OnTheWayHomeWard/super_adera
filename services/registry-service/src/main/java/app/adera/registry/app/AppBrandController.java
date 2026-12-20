package app.adera.registry.app;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import app.adera.registry.common.Errors;
import app.adera.registry.storage.ObjectStorage;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/**
 * An app's face outside the app: its approved name and logo, as shown on push notifications and in the inbox.
 * <ul>
 * <li>{@code GET /api/v1/app-logos/{appId}/{imageId}.png}: PUBLIC (no user), the logo bytes behind a link that never expires.
 * A new logo gets a new image id, so the answer for one link never changes and is cached for a year. Only the app's
 * CURRENT logo is served: an old or made-up image id is 404. Served through the gateway (https), because the storage
 * server's own signed links expire and are plain http, which an iOS notification extension refuses.</li>
 * <li>{@code GET /internal/apps/{appId}/brand}: for notification-service (internal secret).</li>
 * </ul>
 * Partners never choose the picture on a push: it is always the logo staff approved for the app.
 */
@RestController
public class AppBrandController {

	private final MiniAppRepository apps;
	private final ObjectStorage storage;

	public AppBrandController(MiniAppRepository apps, ObjectStorage storage) {
		this.apps = apps;
		this.storage = storage;
	}

	@GetMapping("/api/v1/app-logos/{appId}/{file}")
	@Transactional(readOnly = true)
	public ResponseEntity<byte[]> logo(@PathVariable UUID appId, @PathVariable String file) {
		MiniApp app = apps.findById(appId).orElseThrow(() -> new Errors.NotFound("logo"));
		UUID imageId = app.getLogoImageId();
		if (imageId == null || !file.equals(imageId + ".png")) {
			throw new Errors.NotFound("logo");
		}
		byte[] bytes = storage.get(ObjectStorage.logoKey(appId, imageId));
		if (bytes == null) {
			throw new Errors.NotFound("logo");
		}
		return ResponseEntity.ok()
			.contentType(MediaType.IMAGE_PNG)
			.cacheControl(CacheControl.maxAge(Duration.ofDays(365)).cachePublic().immutable())
			.body(bytes);
	}

	/** {appId, slug, name: {en, am, ...}, logoImageId (null without a logo), brandColor}. 404 for an unknown app. */
	@GetMapping("/internal/apps/{appId}/brand")
	@Transactional(readOnly = true)
	public Map<String, Object> brand(@PathVariable UUID appId) {
		MiniApp app = apps.findById(appId).orElseThrow(() -> new Errors.NotFound("mini app"));
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("appId", app.getId());
		out.put("slug", app.getSlug());
		out.put("name", app.getName());
		out.put("logoImageId", app.getLogoImageId());
		out.put("brandColor", app.getBrandColor());
		return out;
	}

}
