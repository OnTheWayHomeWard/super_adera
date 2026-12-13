package app.adera.partner.member;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import app.adera.partner.common.Cursor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

/** What the partner's own team did in the portal; the owner reads it (GET /partner/api/v1/audit). */
@Repository
public class MemberAuditRepository {

	private final JdbcClient jdbc;
	private final JsonMapper mapper;
	private final Clock clock;

	public MemberAuditRepository(JdbcClient jdbc, JsonMapper mapper, Clock clock) {
		this.jdbc = jdbc;
		this.mapper = mapper;
		this.clock = clock;
	}

	public void record(Member actor, String action, String targetType, String targetId, Map<String, Object> meta, String ip) {
		jdbc.sql("""
				INSERT INTO member_audit (id, partner_id, member_id, member_name, action, target_type, target_id, meta, ip, at)
				VALUES (:id, :p, :m, :name, :action, :tt, :tid, CAST(:meta AS jsonb), :ip, :at)""")
			.param("id", UUID.randomUUID()).param("p", actor.partnerId()).param("m", actor.id()).param("name", actor.name()).param("action", action)
			.param("tt", targetType).param("tid", targetId).param("meta", mapper.writeValueAsString(meta == null ? Map.of() : meta)).param("ip", ip)
			.param("at", Timestamp.from(clock.instant())).update();
	}

	public List<Map<String, Object>> list(UUID partnerId, Cursor cursor, int limit) {
		return jdbc.sql("""
				SELECT id, member_id, member_name, action, target_type, target_id, meta, ip, at FROM member_audit
				WHERE partner_id = :p AND (CAST(:at AS timestamptz) IS NULL OR (at, id) < (CAST(:at AS timestamptz), CAST(:cid AS uuid)))
				ORDER BY at DESC, id DESC LIMIT :limit""")
			.param("p", partnerId).param("at", cursor == null ? null : Timestamp.from(cursor.at()))
			.param("cid", cursor == null ? new UUID(-1L, -1L).toString() : cursor.id()).param("limit", limit)
			.query((rs, n) -> {
				Map<String, Object> row = new java.util.LinkedHashMap<>();
				row.put("id", rs.getObject("id", UUID.class));
				row.put("memberId", rs.getObject("member_id", UUID.class));
				row.put("memberName", rs.getString("member_name"));
				row.put("action", rs.getString("action"));
				row.put("targetType", rs.getString("target_type"));
				row.put("targetId", rs.getString("target_id"));
				row.put("meta", mapper.readValue(rs.getString("meta"), Map.class));
				row.put("ip", rs.getString("ip"));
				row.put("at", rs.getTimestamp("at").toInstant());
				return row;
			}).list();
	}

}
