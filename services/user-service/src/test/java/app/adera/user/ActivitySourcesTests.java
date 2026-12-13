package app.adera.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import app.adera.user.activity.ActivityTicketClient;
import app.adera.user.auth.KratosClient;
import app.adera.user.launch.LaunchSigner;
import app.adera.user.registry.RegistryAppClient;
import app.adera.user.registry.RegistryAppClient.ActivityApp;
import app.adera.user.registry.RegistryAppClient.AppInfo;
import app.adera.user.registry.RegistryAppClient.GrantedPermission;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/** GET /api/v1/activity-sources (docs section 17): who may show this user cards, with tickets, ETag and the removed list. */
@SpringBootTest(properties = { "adera.user.storage.type=memory", "adera.user.alias-hmac-secret=alias-test-secret",
		"adera.user.activity.settings-cache-seconds=0", "adera.user.activity.max-sources=3" })
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ActivitySourcesTests {

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcClient jdbc;

	@MockitoBean
	KratosClient kratos;

	@MockitoBean
	RegistryAppClient registry;

	@MockitoBean
	LaunchSigner signer;

	@MockitoBean
	ActivityTicketClient tickets;

	private final Map<String, AppInfo> apps = new HashMap<>();
	private final Map<UUID, ActivityApp> settings = new java.util.LinkedHashMap<>();
	private boolean killAll;

	private static final List<GrantedPermission> PERMS = List.of(new GrantedPermission("user.basic", "Your Adera id", Map.of(), "x"),
			new GrantedPermission("activity.post", "Post to your Activity", Map.of(), "Show you questions and updates in Activity."));

	@BeforeEach
	void setUp() {
		apps.clear();
		settings.clear();
		killAll = false;
		when(registry.app(any())).thenAnswer(inv -> Optional.ofNullable(apps.get(inv.<String>getArgument(0))));
		when(registry.activitySettings()).thenAnswer(inv -> new RegistryAppClient.ActivitySettings(killAll, new ArrayList<>(settings.values())));
		when(signer.sign(any(), any(), anyList())).thenReturn(new LaunchSigner.Signed("a.b.c", 300));
		when(tickets.sign(anyList())).thenAnswer(inv -> {
			List<ActivityTicketClient.Request> rs = inv.getArgument(0);
			return rs.stream().map(r -> new ActivityTicketClient.Ticket(r.appId(), "ticket-" + r.appId(), Instant.parse("2030-01-01T00:10:00Z"))).toList();
		});
	}

	/** A LIVE app with activities fully set up; returns its id. */
	private UUID app(String name) {
		UUID id = UUID.randomUUID();
		AppInfo info = new AppInfo(id, name + "-" + id.toString().substring(0, 6), Map.of("en", name), "LIVE", "https://" + name + ".example.com", PERMS);
		apps.put(id.toString(), info);
		apps.put(info.slug(), info);
		settings.put(id, activity(id, name, true, false, "LIVE", true, List.of("yes_no", "rating")));
		return id;
	}

	private static ActivityApp activity(UUID id, String name, boolean enabled, boolean killed, String status, boolean granted, List<String> types) {
		return new ActivityApp(id, name, Map.of("en", name, "am", name + " am"), "https://img.example.com/" + name + ".png?sig=" + UUID.randomUUID(),
				UUID.nameUUIDFromBytes(name.getBytes()), status, enabled, killed, types, 3, 24, 120, 4096, "https://" + name + ".example.com/feed",
				"https://" + name + ".example.com/answer", granted);
	}

	private void change(UUID id, java.util.function.UnaryOperator<ActivityApp> f) {
		settings.put(id, f.apply(settings.get(id)));
	}

	private UUID newUser() {
		UUID id = UUID.randomUUID();
		when(kratos.identity(id)).thenReturn(Optional.of(new KratosClient.Identity(id, "u-" + id + "@example.com", null)));
		return id;
	}

	private void openAndAllow(UUID user, UUID app) throws Exception {
		mvc.perform(post("/api/v1/me/apps/{a}/launch", app).header("X-User-Id", user.toString())).andExpect(status().isOk());
		consent(user, app, "GRANTED");
	}

	private void consent(UUID user, UUID app, String state) throws Exception {
		mvc.perform(put("/api/v1/me/apps/{a}/permissions/activity.post", app).header("X-User-Id", user.toString())
			.contentType(MediaType.APPLICATION_JSON).content("{\"state\":\"" + state + "\"}")).andExpect(status().isOk());
	}

	private ResultActions sources(UUID user) throws Exception {
		return mvc.perform(get("/api/v1/activity-sources").header("X-User-Id", user.toString()));
	}

	private String etag(UUID user) throws Exception {
		return sources(user).andReturn().getResponse().getHeader("ETag");
	}

	@Test
	void anAppTheUserOpenedAndAllowedIsASourceWithATicketAndItsLimits() throws Exception {
		UUID u = newUser();
		UUID ride = app("ride");
		openAndAllow(u, ride);
		sources(u).andExpect(status().isOk()).andExpect(header().string("Cache-Control", "private, no-cache")).andExpect(header().exists("ETag"))
			.andExpect(jsonPath("$.killAll").value(false)).andExpect(jsonPath("$.sources.length()").value(1))
			.andExpect(jsonPath("$.sources[0].appId").value(ride.toString())).andExpect(jsonPath("$.sources[0].name.am").value("ride am"))
			.andExpect(jsonPath("$.sources[0].priority").value(10)).andExpect(jsonPath("$.sources[0].feedUrl").value("https://ride.example.com/feed"))
			.andExpect(jsonPath("$.sources[0].ticket").value("ticket-" + ride)).andExpect(jsonPath("$.sources[0].ticketExpiresAt").exists())
			.andExpect(jsonPath("$.sources[0].limits.types[1]").value("rating")).andExpect(jsonPath("$.sources[0].limits.minRefreshSeconds").value(120))
			.andExpect(jsonPath("$.removed.length()").value(0));
		@SuppressWarnings("unchecked")
		ArgumentCaptor<List<ActivityTicketClient.Request>> sent = ArgumentCaptor.forClass(List.class);
		verify(tickets).sign(sent.capture());
		ActivityTicketClient.Request r = sent.getValue().get(0);
		assertThat(r.alias()).startsWith("u_p_");
		assertThat(r.lang()).isEqualTo("en");
		assertThat(r.lim()).containsEntry("maxCards", 3).containsEntry("maxHours", 24).containsEntry("maxCardBytes", 4096).doesNotContainKey("minRefreshSeconds");
	}

	@Test
	void theSameAnswerGives304WithoutSigningEvenThoughTheLogoLinkChanged() throws Exception {
		UUID u = newUser();
		UUID ride = app("ride");
		openAndAllow(u, ride);
		String tag = etag(u);
		clearInvocations(tickets);
		change(ride, a -> activity(ride, "ride", true, false, "LIVE", true, List.of("yes_no", "rating")));   // a fresh signed logo link
		mvc.perform(get("/api/v1/activity-sources").header("X-User-Id", u.toString()).header("If-None-Match", tag))
			.andExpect(status().isNotModified()).andExpect(header().string("ETag", tag));
		verify(tickets, never()).sign(anyList());
		// a type change is a different answer
		change(ride, a -> activity(ride, "ride", true, false, "LIVE", true, List.of("yes_no")));
		mvc.perform(get("/api/v1/activity-sources").header("X-User-Id", u.toString()).header("If-None-Match", tag))
			.andExpect(status().isOk()).andExpect(jsonPath("$.sources[0].limits.types.length()").value(1));
	}

	@Test
	void killedDisabledNotLiveNotGrantedOrWithoutConsentAreRemoved() throws Exception {
		UUID u = newUser();
		UUID ride = app("ride");
		UUID shop = app("shop");
		UUID food = app("food");
		openAndAllow(u, ride);
		openAndAllow(u, shop);
		mvc.perform(post("/api/v1/me/apps/{a}/launch", food).header("X-User-Id", u.toString())).andExpect(status().isOk());   // opened, never allowed
		sources(u).andExpect(jsonPath("$.sources.length()").value(2)).andExpect(jsonPath("$.removed[0]").value(food.toString()));

		change(ride, a -> activity(ride, "ride", true, true, "LIVE", true, a.allowedTypes()));
		sources(u).andExpect(jsonPath("$.sources.length()").value(1)).andExpect(jsonPath("$.removed.length()").value(2))
			.andExpect(jsonPath("$.removed[?(@=='" + ride + "')]").exists());
		change(ride, a -> activity(ride, "ride", false, false, "LIVE", true, a.allowedTypes()));
		sources(u).andExpect(jsonPath("$.removed[?(@=='" + ride + "')]").exists());
		change(ride, a -> activity(ride, "ride", true, false, "PAUSED", true, a.allowedTypes()));
		sources(u).andExpect(jsonPath("$.removed[?(@=='" + ride + "')]").exists());
		change(ride, a -> activity(ride, "ride", true, false, "LIVE", false, a.allowedTypes()));
		sources(u).andExpect(jsonPath("$.removed[?(@=='" + ride + "')]").exists());
		change(ride, a -> activity(ride, "ride", true, false, "LIVE", true, a.allowedTypes()));
		sources(u).andExpect(jsonPath("$.sources.length()").value(2));

		consent(u, shop, "DENIED");
		sources(u).andExpect(jsonPath("$.sources.length()").value(1)).andExpect(jsonPath("$.sources[0].appId").value(ride.toString()))
			.andExpect(jsonPath("$.removed[?(@=='" + shop + "')]").exists());
	}

	@Test
	void theGlobalKillSwitchEmptiesTheList() throws Exception {
		UUID u = newUser();
		UUID ride = app("ride");
		openAndAllow(u, ride);
		killAll = true;
		clearInvocations(tickets);
		sources(u).andExpect(status().isOk()).andExpect(jsonPath("$.killAll").value(true)).andExpect(jsonPath("$.sources.length()").value(0))
			.andExpect(jsonPath("$.removed[0]").value(ride.toString()));
	}

	@Test
	void appsNotOpenedFor90DaysDropOutAndAtMostMaxSourcesMostRecentFirst() throws Exception {
		UUID u = newUser();
		List<UUID> ids = new ArrayList<>();
		for (String n : List.of("a1", "a2", "a3", "a4")) {
			UUID id = app(n);
			openAndAllow(u, id);
			ids.add(id);
		}
		// opened 1, 2, 3, 4 days ago: a4 is the oldest
		for (int i = 0; i < ids.size(); i++) {
			jdbc.sql("UPDATE app_user_alias SET last_opened_at = now() - make_interval(days => :d) WHERE user_id = :u AND app_id = :a")
				.param("d", i + 1).param("u", u).param("a", ids.get(i)).update();
		}
		// max-sources is 3 in this test
		sources(u).andExpect(jsonPath("$.sources.length()").value(3)).andExpect(jsonPath("$.sources[0].appId").value(ids.get(0).toString()))
			.andExpect(jsonPath("$.sources[2].appId").value(ids.get(2).toString())).andExpect(jsonPath("$.removed[0]").value(ids.get(3).toString()));
		jdbc.sql("UPDATE app_user_alias SET last_opened_at = now() - interval '91 days' WHERE user_id = :u AND app_id = :a").param("u", u).param("a", ids.get(0)).update();
		sources(u).andExpect(jsonPath("$.sources.length()").value(3)).andExpect(jsonPath("$.sources[0].appId").value(ids.get(1).toString()))
			.andExpect(jsonPath("$.removed[?(@=='" + ids.get(0) + "')]").exists());
		// opening it again brings it back, first
		mvc.perform(post("/api/v1/me/apps/{a}/launch", ids.get(0)).header("X-User-Id", u.toString())).andExpect(status().isOk());
		sources(u).andExpect(jsonPath("$.sources[0].appId").value(ids.get(0).toString()));
	}

	@Test
	void launchWritesLastOpenedAtAtMostOnceAnHour() throws Exception {
		UUID u = newUser();
		UUID ride = app("ride");
		mvc.perform(post("/api/v1/me/apps/{a}/launch", ride).header("X-User-Id", u.toString())).andExpect(status().isOk());
		jdbc.sql("UPDATE app_user_alias SET last_opened_at = now() - interval '30 minutes' WHERE user_id = :u").param("u", u).update();
		Instant before = jdbc.sql("SELECT last_opened_at FROM app_user_alias WHERE user_id = :u").param("u", u).query(java.sql.Timestamp.class).single().toInstant();
		mvc.perform(post("/api/v1/me/apps/{a}/launch", ride).header("X-User-Id", u.toString())).andExpect(status().isOk());
		Instant same = jdbc.sql("SELECT last_opened_at FROM app_user_alias WHERE user_id = :u").param("u", u).query(java.sql.Timestamp.class).single().toInstant();
		assertThat(same).isEqualTo(before);
		jdbc.sql("UPDATE app_user_alias SET last_opened_at = now() - interval '2 hours' WHERE user_id = :u").param("u", u).update();
		mvc.perform(post("/api/v1/me/apps/{a}/launch", ride).header("X-User-Id", u.toString())).andExpect(status().isOk());
		Instant later = jdbc.sql("SELECT last_opened_at FROM app_user_alias WHERE user_id = :u").param("u", u).query(java.sql.Timestamp.class).single().toInstant();
		assertThat(later).isAfter(before);
	}

	@Test
	void aUserWithoutAppsGetsAnEmptyListAndNoSigning() throws Exception {
		UUID u = newUser();
		app("ride");
		clearInvocations(tickets);
		sources(u).andExpect(status().isOk()).andExpect(jsonPath("$.sources.length()").value(0)).andExpect(jsonPath("$.removed.length()").value(0));
		verify(tickets, never()).sign(anyList());
	}

}
