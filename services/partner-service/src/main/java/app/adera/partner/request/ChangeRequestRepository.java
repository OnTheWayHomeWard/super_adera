package app.adera.partner.request;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import app.adera.partner.common.Cursor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

@Repository
public class ChangeRequestRepository {

	/** One request as stored (payload and applyError already parsed). */
	public record Row(UUID id, UUID partnerId, UUID appId, String type, Map<String, Object> payload, String status, String message, String decisionReason,
			UUID decidedBy, Instant decidedAt, Map<String, Object> applyError, UUID createdBy, String createdByName, Instant createdAt, Instant updatedAt) {
	}

	public record Filter(String status, String type, UUID partnerId, UUID appId, Collection<UUID> appIds) {
	}

	private final JdbcClient jdbc;
	private final JsonMapper mapper;

	public ChangeRequestRepository(JdbcClient jdbc, JsonMapper mapper) {
		this.jdbc = jdbc;
		this.mapper = mapper;
	}

	private static Timestamp ts(Instant i) {
		return i == null ? null : Timestamp.from(i);
	}

	private static Instant instant(ResultSet rs, String c) throws SQLException {
		Timestamp t = rs.getTimestamp(c);
		return t == null ? null : t.toInstant();
	}

	@SuppressWarnings("unchecked")
	private Row map(ResultSet rs, int n) throws SQLException {
		String err = rs.getString("apply_error");
		return new Row(rs.getObject("id", UUID.class), rs.getObject("partner_id", UUID.class), rs.getObject("app_id", UUID.class), rs.getString("type"),
				mapper.readValue(rs.getString("payload"), Map.class), rs.getString("status"), rs.getString("message"), rs.getString("decision_reason"),
				rs.getObject("decided_by", UUID.class), instant(rs, "decided_at"), err == null ? null : mapper.readValue(err, Map.class),
				rs.getObject("created_by_member", UUID.class), rs.getString("member_name"), instant(rs, "created_at"), instant(rs, "updated_at"));
	}

	private static final String SELECT = "SELECT r.*, m.name AS member_name FROM change_request r JOIN partner_member m ON m.id = r.created_by_member ";

	public Optional<Row> find(UUID id) {
		return jdbc.sql(SELECT + "WHERE r.id = :id").param("id", id).query(this::map).optional();
	}

	public Optional<Row> lock(UUID id) {
		return jdbc.sql(SELECT + "WHERE r.id = :id FOR UPDATE OF r").param("id", id).query(this::map).optional();
	}

	/** Newest first. appIds: when not null, only requests about these apps (an empty list matches nothing). */
	public List<Row> search(Filter f, Cursor cursor, int limit) {
		if (f.appIds() != null && f.appIds().isEmpty()) {
			return List.of();
		}
		StringBuilder sql = new StringBuilder(SELECT).append("WHERE TRUE");
		Map<String, Object> params = new LinkedHashMap<>();
		if (f.status() != null) {
			sql.append(" AND r.status = :status");
			params.put("status", f.status());
		}
		if (f.type() != null) {
			sql.append(" AND r.type = :type");
			params.put("type", f.type());
		}
		if (f.partnerId() != null) {
			sql.append(" AND r.partner_id = :partner");
			params.put("partner", f.partnerId());
		}
		if (f.appId() != null) {
			sql.append(" AND r.app_id = :app");
			params.put("app", f.appId());
		}
		if (f.appIds() != null) {
			sql.append(" AND r.app_id IN (:apps)");
			params.put("apps", new ArrayList<>(f.appIds()));
		}
		if (cursor != null) {
			sql.append(" AND (r.created_at, r.id) < (:at, CAST(:cid AS uuid))");
			params.put("at", ts(cursor.at()));
			params.put("cid", cursor.id());
		}
		sql.append(" ORDER BY r.created_at DESC, r.id DESC LIMIT :limit");
		params.put("limit", limit);
		return jdbc.sql(sql.toString()).params(params).query(this::map).list();
	}

	public void insert(Row r) {
		jdbc.sql("""
				INSERT INTO change_request (id, partner_id, app_id, type, payload, status, message, created_by_member, created_at, updated_at)
				VALUES (:id, :p, :a, :type, CAST(:payload AS jsonb), 'PENDING', :msg, :by, :at, :at)""")
			.param("id", r.id()).param("p", r.partnerId()).param("a", r.appId()).param("type", r.type()).param("payload", mapper.writeValueAsString(r.payload()))
			.param("msg", r.message()).param("by", r.createdBy()).param("at", ts(r.createdAt())).update();
	}

	public void decide(UUID id, String status, String reason, UUID by, Instant now) {
		jdbc.sql("UPDATE change_request SET status = :s, decision_reason = :r, decided_by = :by, decided_at = :now, apply_error = NULL, updated_at = :now WHERE id = :id")
			.param("id", id).param("s", status).param("r", reason).param("by", by).param("now", ts(now)).update();
	}

	public void applyFailed(UUID id, Map<String, Object> error, Instant now) {
		jdbc.sql("UPDATE change_request SET apply_error = CAST(:e AS jsonb), updated_at = :now WHERE id = :id")
			.param("id", id).param("e", mapper.writeValueAsString(error)).param("now", ts(now)).update();
	}

	public void addMessage(UUID requestId, String kind, UUID authorId, String authorName, String text, Instant now) {
		jdbc.sql("INSERT INTO change_request_message (id, request_id, author_kind, author_id, author_name, text, at) VALUES (:id, :r, :k, :a, :n, :t, :at)")
			.param("id", UUID.randomUUID()).param("r", requestId).param("k", kind).param("a", authorId).param("n", authorName).param("t", text)
			.param("at", ts(now)).update();
		jdbc.sql("UPDATE change_request SET updated_at = :now WHERE id = :id").param("id", requestId).param("now", ts(now)).update();
	}

	public List<Map<String, Object>> messages(UUID requestId) {
		return jdbc.sql("SELECT author_kind, author_id, author_name, text, at FROM change_request_message WHERE request_id = :r ORDER BY at, id")
			.param("r", requestId).query((rs, n) -> {
				Map<String, Object> m = new LinkedHashMap<>();
				m.put("from", rs.getString("author_kind"));
				m.put("authorId", rs.getObject("author_id", UUID.class));
				m.put("name", rs.getString("author_name"));
				m.put("text", rs.getString("text"));
				m.put("at", rs.getTimestamp("at").toInstant());
				return m;
			}).list();
	}

}
