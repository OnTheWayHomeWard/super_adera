package app.adera.user.activity;

import java.util.Map;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** The super app reports a card, and the cards it dropped (see {@link ActivityFeedbackService}). */
@RestController
public class ActivityFeedbackController {

	private final ActivityFeedbackService service;

	public ActivityFeedbackController(ActivityFeedbackService service) {
		this.service = service;
	}

	@PostMapping("/api/v1/activity-reports")
	@ResponseStatus(HttpStatus.CREATED)
	public Map<String, Object> report(@RequestHeader("X-User-Id") UUID userId, @RequestBody Map<String, Object> body) {
		return Map.of("id", service.report(userId, body));
	}

	@PostMapping("/api/v1/activity-drops")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void drops(@RequestHeader("X-User-Id") UUID userId, @RequestBody Map<String, Object> body) {
		service.drops(userId, body);
	}

}
