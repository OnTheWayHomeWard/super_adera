package app.adera.partner.member;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import app.adera.partner.auth.AppRole;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class MemberRepository {

	private final JdbcClient jdbc;

	public MemberRepository(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	private static Instant instant(ResultSet rs, String column) throws SQLException {
		Timestamp t = rs.getTimestamp(column);
		return t == null ? null : t.toInstant();
	}

	private static Timestamp ts(Instant i) {
		return i == null ? null : Timestamp.from(i);
	}

	private static Member map(ResultSet rs, int n) throws SQLException {
		return new Member(rs.getObject("id", UUID.class), rs.getObject("partner_id", UUID.class), rs.getObject("identity_id", UUID.class),
				rs.getString("email"), rs.getString("name"), rs.getString("phone"), rs.getString("title"), rs.getBoolean("is_owner"), rs.getString("status"),
				instant(rs, "invited_at"), instant(rs, "last_sign_in_at"), instant(rs, "created_at"), instant(rs, "updated_at"));
	}

	public Optional<Member> find(UUID id) {
		return jdbc.sql("SELECT * FROM partner_member WHERE id = :id").param("id", id).query(MemberRepository::map).optional();
	}

	public Optional<Member> findByIdentity(UUID identityId) {
		return jdbc.sql("SELECT * FROM partner_member WHERE identity_id = :id").param("id", identityId).query(MemberRepository::map).optional();
	}

	public Optional<Member> owner(UUID partnerId) {
		return jdbc.sql("SELECT * FROM partner_member WHERE partner_id = :p AND is_owner AND status = 'ACTIVE'").param("p", partnerId)
			.query(MemberRepository::map).optional();
	}

	public Map<UUID, Member> owners(List<UUID> partnerIds) {
		Map<UUID, Member> out = new LinkedHashMap<>();
		if (!partnerIds.isEmpty()) {
			jdbc.sql("SELECT * FROM partner_member WHERE partner_id IN (:ids) AND is_owner AND status = 'ACTIVE'").param("ids", partnerIds)
				.query(MemberRepository::map).list().forEach(m -> out.put(m.partnerId(), m));
		}
		return out;
	}

	/** Active members, owner first, then by name. */
	public List<Member> active(UUID partnerId) {
		return jdbc.sql("SELECT * FROM partner_member WHERE partner_id = :p AND status = 'ACTIVE' ORDER BY is_owner DESC, lower(name), created_at")
			.param("p", partnerId).query(MemberRepository::map).list();
	}

	public List<Member> activeByEmail(String email) {
		return jdbc.sql("SELECT * FROM partner_member WHERE lower(email) = lower(:e) AND status = 'ACTIVE'").param("e", email)
			.query(MemberRepository::map).list();
	}

	public void insert(Member m, UUID createdByStaff, UUID createdByMember) {
		jdbc.sql("""
				INSERT INTO partner_member (id, partner_id, identity_id, email, name, phone, title, is_owner, status, invited_at,
				                            created_by_staff, created_by_member, created_at, updated_at)
				VALUES (:id, :p, :identity, :email, :name, :phone, :title, :owner, 'ACTIVE', :invited, :staff, :member, :at, :at)""")
			.param("id", m.id()).param("p", m.partnerId()).param("identity", m.identityId()).param("email", m.email()).param("name", m.name())
			.param("phone", m.phone()).param("title", m.title()).param("owner", m.owner()).param("invited", ts(m.invitedAt()))
			.param("staff", createdByStaff).param("member", createdByMember).param("at", ts(m.createdAt())).update();
	}

	public void update(UUID id, String name, String phone, String title, Instant now) {
		jdbc.sql("UPDATE partner_member SET name = :n, phone = :p, title = :t, updated_at = :now WHERE id = :id")
			.param("id", id).param("n", name).param("p", phone).param("t", title).param("now", ts(now)).update();
	}

	public void remove(UUID id, Instant now) {
		jdbc.sql("UPDATE partner_member SET status = 'REMOVED', is_owner = FALSE, removed_at = :now, updated_at = :now WHERE id = :id")
			.param("id", id).param("now", ts(now)).update();
		jdbc.sql("DELETE FROM member_app_access WHERE member_id = :id").param("id", id).update();
	}

	public void makeOwner(UUID id, Instant now) {
		jdbc.sql("DELETE FROM member_app_access WHERE member_id = :id").param("id", id).update();
		jdbc.sql("UPDATE partner_member SET is_owner = TRUE, updated_at = :now WHERE id = :id").param("id", id).param("now", ts(now)).update();
	}

	public void invited(UUID id, Instant now) {
		jdbc.sql("UPDATE partner_member SET invited_at = :now WHERE id = :id").param("id", id).param("now", ts(now)).update();
	}

	/** At most once a minute per person, so the gateway's check on every request does not write every time. */
	public void signedIn(UUID id, Instant now) {
		jdbc.sql("UPDATE partner_member SET last_sign_in_at = :now WHERE id = :id AND (last_sign_in_at IS NULL OR last_sign_in_at < :before)")
			.param("id", id).param("now", ts(now)).param("before", ts(now.minusSeconds(60))).update();
	}

	// ---- per-app access ----

	public Map<UUID, AppRole> access(UUID memberId) {
		Map<UUID, AppRole> out = new LinkedHashMap<>();
		jdbc.sql("SELECT app_id, role FROM member_app_access WHERE member_id = :m ORDER BY created_at").param("m", memberId)
			.query((rs, n) -> out.put(rs.getObject("app_id", UUID.class), AppRole.valueOf(rs.getString("role")))).list();
		return out;
	}

	public void replaceAccess(UUID memberId, Map<UUID, AppRole> access, Instant now) {
		jdbc.sql("DELETE FROM member_app_access WHERE member_id = :m").param("m", memberId).update();
		access.forEach((app, role) -> jdbc.sql("INSERT INTO member_app_access (member_id, app_id, role, created_at) VALUES (:m, :a, :r, :now)")
			.param("m", memberId).param("a", app).param("r", role.name()).param("now", ts(now)).update());
	}

}
