package app.adera.user.activity;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Once a day: activity reports and dropped-card counts older than 90 days are deleted (a report holds a card a user saw; nobody needs
 * it after that). Safe to run on several instances at once: it only deletes.
 */
@Component
public class ActivityCleanup {

	private static final Logger log = LoggerFactory.getLogger(ActivityCleanup.class);
	static final int KEEP_DAYS = 90;

	private final JdbcClient jdbc;
	private final Clock clock;

	public ActivityCleanup(JdbcClient jdbc, Clock clock) {
		this.jdbc = jdbc;
		this.clock = clock;
	}

	@Scheduled(cron = "0 23 3 * * *", zone = "UTC")
	void daily() {
		try {
			runOnce();
		}
		catch (RuntimeException e) {
			log.error("activity cleanup failed: {}", e.toString());
		}
	}

	/** @return how many reports were deleted */
	public int runOnce() {
		int reports = jdbc.sql("DELETE FROM activity_report WHERE created_at < :cut")
			.param("cut", Timestamp.from(clock.instant().minus(Duration.ofDays(KEEP_DAYS)))).update();
		int drops = jdbc.sql("DELETE FROM activity_drop_daily WHERE day < :cut")
			.param("cut", LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC).minusDays(KEEP_DAYS)).update();
		if (reports > 0 || drops > 0) {
			log.info("activity cleanup: {} reports and {} daily drop counts older than {} days deleted", reports, drops, KEEP_DAYS);
		}
		return reports;
	}

}
