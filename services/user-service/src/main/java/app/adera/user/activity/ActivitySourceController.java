package app.adera.user.activity;

import java.util.Map;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/** The super app asks which mini apps to fetch activity cards from (see {@link ActivitySourceService}). */
@RestController
public class ActivitySourceController {

	/** The phone must revalidate every time (the kill switch has to bite), but may keep its copy and send If-None-Match. */
	static final String CACHE_CONTROL = "private, no-cache";

	private final ActivitySourceService service;

	public ActivitySourceController(ActivitySourceService service) {
		this.service = service;
	}

	@GetMapping("/api/v1/activity-sources")
	public ResponseEntity<Map<String, Object>> sources(@RequestHeader("X-User-Id") UUID userId,
			@RequestHeader(value = "If-None-Match", required = false) String ifNoneMatch) {
		ActivitySourceService.Result result = service.sources(userId, ifNoneMatch);
		ResponseEntity.BodyBuilder answer = ResponseEntity.status(result.body() == null ? HttpStatus.NOT_MODIFIED : HttpStatus.OK)
			.eTag(result.etag()).header("Cache-Control", CACHE_CONTROL);
		return result.body() == null ? answer.build() : answer.body(result.body());
	}

}
