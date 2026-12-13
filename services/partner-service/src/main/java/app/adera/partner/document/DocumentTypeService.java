package app.adera.partner.document;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import app.adera.partner.auth.StaffActor;
import app.adera.partner.client.RegistryClient;
import app.adera.partner.common.ApiException;
import app.adera.partner.common.Fields;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/** The staff-managed list of document kinds staff can request from partners ("Business licence", "TIN certificate" ...). */
@Service
public class DocumentTypeService {

	private static final Set<String> FIELDS = Set.of("name", "description", "active");
	private static final Set<String> LANGS = Set.of("en", "am", "om");

	private final JdbcClient jdbc;
	private final JsonMapper mapper;
	private final RegistryClient registry;
	private final Clock clock;

	public DocumentTypeService(JdbcClient jdbc, JsonMapper mapper, RegistryClient registry, Clock clock) {
		this.jdbc = jdbc;
		this.mapper = mapper;
		this.registry = registry;
		this.clock = clock;
	}

	@SuppressWarnings("unchecked")
	private Map<String, Object> map(java.sql.ResultSet rs) throws java.sql.SQLException {
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("id", rs.getObject("id", UUID.class));
		out.put("name", mapper.readValue(rs.getString("name"), Map.class));
		out.put("description", rs.getString("description"));
		out.put("active", rs.getBoolean("active"));
		out.put("createdAt", rs.getTimestamp("created_at").toInstant());
		out.put("updatedAt", rs.getTimestamp("updated_at").toInstant());
		return out;
	}

	@Transactional(readOnly = true)
	public List<Map<String, Object>> list() {
		return jdbc.sql("SELECT * FROM document_type ORDER BY active DESC, name->>'en'").query((rs, n) -> map(rs)).list();
	}

	@Transactional(readOnly = true)
	public Optional<Map<String, Object>> find(UUID id) {
		return jdbc.sql("SELECT * FROM document_type WHERE id = :id").param("id", id).query((rs, n) -> map(rs)).optional();
	}

	@Transactional
	public Map<String, Object> create(Map<String, Object> body, StaffActor actor) {
		Map<String, String> errors = new LinkedHashMap<>();
		Fields.onlyKnown(body, FIELDS, errors);
		Map<String, String> name = name(body.get("name"), errors);
		String description = Fields.text(body, "description", 500, errors);
		boolean active = active(body, true, errors);
		Fields.throwIfAny(errors);
		UUID id = UUID.randomUUID();
		Timestamp now = Timestamp.from(clock.instant());
		jdbc.sql("INSERT INTO document_type (id, name, description, active, created_at, updated_at) VALUES (:id, CAST(:n AS jsonb), :d, :a, :now, :now)")
			.param("id", id).param("n", mapper.writeValueAsString(name)).param("d", description).param("a", active).param("now", now).update();
		audit(actor, id, name, active);
		return find(id).orElseThrow();
	}

	@Transactional
	@SuppressWarnings("unchecked")
	public Map<String, Object> update(UUID id, Map<String, Object> body, StaffActor actor) {
		Map<String, Object> current = find(id).orElseThrow(ApiException::notFound);
		Map<String, String> errors = new LinkedHashMap<>();
		Fields.onlyKnown(body, FIELDS, errors);
		Map<String, String> name = body.containsKey("name") ? name(body.get("name"), errors) : (Map<String, String>) current.get("name");
		String description = body.containsKey("description") ? Fields.text(body, "description", 500, errors) : (String) current.get("description");
		boolean active = active(body, (Boolean) current.get("active"), errors);
		Fields.throwIfAny(errors);
		jdbc.sql("UPDATE document_type SET name = CAST(:n AS jsonb), description = :d, active = :a, updated_at = :now WHERE id = :id")
			.param("id", id).param("n", mapper.writeValueAsString(name)).param("d", description).param("a", active)
			.param("now", Timestamp.from(clock.instant())).update();
		audit(actor, id, name, active);
		return find(id).orElseThrow();
	}

	private void audit(StaffActor actor, UUID id, Map<String, String> name, boolean active) {
		Map<String, Object> meta = new LinkedHashMap<>();
		meta.put("name", name);
		meta.put("active", active);
		registry.audit(actor, "document_type.set", "document_type", id.toString(), meta);
	}

	private static boolean active(Map<String, Object> body, boolean fallback, Map<String, String> errors) {
		if (!body.containsKey("active")) {
			return fallback;
		}
		if (body.get("active") instanceof Boolean b) {
			return b;
		}
		errors.put("active", "must be true or false");
		return fallback;
	}

	private static Map<String, String> name(Object raw, Map<String, String> errors) {
		if (!(raw instanceof Map<?, ?> m)) {
			errors.put("name", "required: {\"en\": \"Business licence\", \"am\": \"...\"}");
			return null;
		}
		Map<String, String> out = new LinkedHashMap<>();
		for (Map.Entry<?, ?> e : m.entrySet()) {
			String lang = String.valueOf(e.getKey());
			if (!LANGS.contains(lang)) {
				errors.put("name", "unsupported language '" + lang + "' (use en, am, om)");
				return null;
			}
			String text = e.getValue() == null ? "" : String.valueOf(e.getValue()).strip();
			if (text.length() > 100) {
				errors.put("name", lang + " is longer than 100 characters");
				return null;
			}
			if (!text.isEmpty()) {
				out.put(lang, text);
			}
		}
		if (!out.containsKey("en")) {
			errors.put("name", "an English ('en') name is required");
			return null;
		}
		return out;
	}

}
