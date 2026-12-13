package app.adera.payment.settings;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

import app.adera.payment.auth.StaffActor;
import app.adera.payment.auth.StaffRole;
import app.adera.payment.clients.AuditClient;
import app.adera.payment.common.ApiException;
import app.adera.payment.common.Fields;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** The banks partners can be paid to in ETB. Staff keep the list; partners see the visible ones. */
@Service
public class BankService {

	public record Bank(UUID id, String code, Map<String, String> name, String accountNumberPattern, String accountNumberHint, boolean visible,
			String logoUrl) {

		/** The whole account number must match the bank's pattern. */
		public boolean accepts(String accountNumber) {
			return Pattern.compile(accountNumberPattern).matcher(accountNumber).matches();
		}

		public String displayName() {
			return name == null ? code : name.getOrDefault("en", code);
		}

	}

	static final Set<String> FIELDS = Set.of("code", "name", "accountNumberPattern", "accountNumberHint", "visible", "logo", "logoUrl");
	private static final Pattern CODE = Pattern.compile("^[A-Z0-9_]{2,30}$");

	private final JdbcClient jdbc;
	private final JsonMapper json;
	private final AuditClient audit;
	private final Clock clock;

	public BankService(JdbcClient jdbc, JsonMapper json, AuditClient audit, Clock clock) {
		this.jdbc = jdbc;
		this.json = json;
		this.audit = audit;
		this.clock = clock;
	}

	@Transactional(readOnly = true)
	public List<Bank> list(boolean visibleOnly) {
		return jdbc.sql("SELECT * FROM bank " + (visibleOnly ? "WHERE visible " : "") + "ORDER BY name ->> 'en', code").query((rs, n) -> map(rs)).list();
	}

	@Transactional(readOnly = true)
	public Optional<Bank> find(UUID id) {
		return jdbc.sql("SELECT * FROM bank WHERE id = :id").param("id", id).query((rs, n) -> map(rs)).optional();
	}

	@Transactional
	public Bank create(Map<String, Object> body, StaffActor actor) {
		actor.role().require(StaffRole.ADMIN);
		Map<String, String> errors = new LinkedHashMap<>();
		Bank bank = read(body, null, errors);
		if (!errors.isEmpty()) {
			throw ApiException.validation(errors);
		}
		UUID id = UUID.randomUUID();
		Timestamp now = Timestamp.from(clock.instant());
		try {
			jdbc.sql("""
					INSERT INTO bank (id, code, name, account_number_pattern, account_number_hint, visible, logo_url, created_at, updated_at)
					VALUES (:id, :code, CAST(:name AS jsonb), :pattern, :hint, :visible, :logo, :now, :now)""")
				.param("id", id).param("code", bank.code()).param("name", json.writeValueAsString(bank.name())).param("pattern", bank.accountNumberPattern())
				.param("hint", bank.accountNumberHint()).param("visible", bank.visible()).param("logo", bank.logoUrl()).param("now", now).update();
		}
		catch (DuplicateKeyException e) {
			throw ApiException.withFields(409, "duplicate_code", Map.of("code", "another bank has this code"));
		}
		Bank created = find(id).orElseThrow();
		audit.record(actor.id().toString(), actor.role().name(), "bank.create", "bank", id.toString(), view(created), actor.ip());
		return created;
	}

	@Transactional
	public Bank update(UUID id, Map<String, Object> body, StaffActor actor) {
		actor.role().require(StaffRole.ADMIN);
		Bank current = find(id).orElseThrow(ApiException::notFound);
		Map<String, String> errors = new LinkedHashMap<>();
		Bank bank = read(body, current, errors);
		if (!errors.isEmpty()) {
			throw ApiException.validation(errors);
		}
		try {
			jdbc.sql("""
					UPDATE bank SET code = :code, name = CAST(:name AS jsonb), account_number_pattern = :pattern, account_number_hint = :hint,
					  visible = :visible, logo_url = :logo, updated_at = :now WHERE id = :id""")
				.param("id", id).param("code", bank.code()).param("name", json.writeValueAsString(bank.name())).param("pattern", bank.accountNumberPattern())
				.param("hint", bank.accountNumberHint()).param("visible", bank.visible()).param("logo", bank.logoUrl())
				.param("now", Timestamp.from(clock.instant())).update();
		}
		catch (DuplicateKeyException e) {
			throw ApiException.withFields(409, "duplicate_code", Map.of("code", "another bank has this code"));
		}
		Bank updated = find(id).orElseThrow();
		Map<String, Object> meta = new LinkedHashMap<>();
		meta.put("before", view(current));
		meta.put("after", view(updated));
		audit.record(actor.id().toString(), actor.role().name(), "bank.update", "bank", id.toString(), meta, actor.ip());
		return updated;
	}

	/** Reads a create (current == null: code, name.en and pattern required) or a merge-patch. */
	private Bank read(Map<String, Object> body, Bank current, Map<String, String> errors) {
		Fields.onlyKnown(body, FIELDS, errors);
		String code = current == null ? null : current.code();
		if (body.containsKey("code") || current == null) {
			code = body.get("code") instanceof String s && CODE.matcher(s.trim().toUpperCase()).matches() ? s.trim().toUpperCase() : null;
			if (code == null) {
				errors.put("code", "required: 2-30 letters, digits or _ (e.g. CBE)");
			}
		}
		Map<String, String> name = current == null ? null : current.name();
		if (body.containsKey("name") || current == null) {
			name = null;
			if (body.get("name") instanceof Map<?, ?> m && m.get("en") instanceof String en && !en.isBlank() && en.length() <= 100) {
				name = new LinkedHashMap<>();
				name.put("en", en.trim());
				if (m.get("am") instanceof String am && !am.isBlank() && am.length() <= 100) {
					name.put("am", am.trim());
				}
				else if (m.get("am") != null) {
					errors.put("name", "am must be text up to 100 characters");
				}
			}
			else {
				errors.put("name", "required: {\"en\": \"Commercial Bank of Ethiopia\", \"am\": \"...\"} (en 1-100 characters)");
			}
		}
		String pattern = current == null ? null : current.accountNumberPattern();
		if (body.containsKey("accountNumberPattern") || current == null) {
			pattern = body.get("accountNumberPattern") instanceof String s && !s.isBlank() && s.length() <= 200 ? s.trim() : null;
			if (pattern == null) {
				errors.put("accountNumberPattern", "required: a regular expression the whole account number must match, e.g. ^1000\\d{9}$");
			}
			else {
				try {
					Pattern.compile(pattern);
				}
				catch (PatternSyntaxException e) {
					errors.put("accountNumberPattern", "is not a valid regular expression");
				}
			}
		}
		String hint = current == null ? null : current.accountNumberHint();
		if (body.containsKey("accountNumberHint")) {
			Object h = body.get("accountNumberHint");
			if (h == null) {
				hint = null;
			}
			else if (h instanceof String s && s.length() <= 200) {
				hint = s.trim().isEmpty() ? null : s.trim();
			}
			else {
				errors.put("accountNumberHint", "text up to 200 characters");
			}
		}
		boolean visible = current == null || current.visible();
		if (body.containsKey("visible")) {
			if (body.get("visible") instanceof Boolean b) {
				visible = b;
			}
			else {
				errors.put("visible", "must be true or false");
			}
		}
		String logo = current == null ? null : current.logoUrl();
		for (String key : List.of("logo", "logoUrl")) {
			if (body.containsKey(key)) {
				Object l = body.get(key);
				if (l == null) {
					logo = null;
				}
				else if (l instanceof String s && s.length() <= 500 && (s.startsWith("https://") || s.startsWith("/"))) {
					logo = s;
				}
				else {
					errors.put(key, "an https:// address or a path, up to 500 characters (or null)");
				}
			}
		}
		return new Bank(current == null ? null : current.id(), code, name, pattern, hint, visible, logo);
	}

	public static Map<String, Object> view(Bank b) {
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("id", b.id());
		out.put("code", b.code());
		out.put("name", b.name());
		out.put("logoUrl", b.logoUrl());
		out.put("accountNumberPattern", b.accountNumberPattern());
		out.put("accountNumberHint", b.accountNumberHint());
		out.put("visible", b.visible());
		return out;
	}

	private Bank map(java.sql.ResultSet rs) throws java.sql.SQLException {
		return new Bank(rs.getObject("id", UUID.class), rs.getString("code"), json.readValue(rs.getString("name"), new TypeReference<Map<String, String>>() {
		}), rs.getString("account_number_pattern"), rs.getString("account_number_hint"), rs.getBoolean("visible"), rs.getString("logo_url"));
	}

}
