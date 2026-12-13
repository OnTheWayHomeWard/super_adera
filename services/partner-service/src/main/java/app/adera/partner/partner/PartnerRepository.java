package app.adera.partner.partner;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

import app.adera.partner.common.Cursor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class PartnerRepository {

	private final JdbcClient jdbc;

	public PartnerRepository(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	static Instant instant(ResultSet rs, String column) throws SQLException {
		Timestamp t = rs.getTimestamp(column);
		return t == null ? null : t.toInstant();
	}

	static Timestamp ts(Instant i) {
		return i == null ? null : Timestamp.from(i);
	}

	private static Partner map(ResultSet rs, int n) throws SQLException {
		return new Partner(rs.getObject("id", UUID.class), rs.getString("status"), rs.getString("status_reason"), rs.getString("kyc_status"),
				rs.getString("kyc_note"), rs.getObject("kyc_decided_by", UUID.class), instant(rs, "kyc_decided_at"),
				new Partner.Company(rs.getString("legal_name"), rs.getString("trade_name"), rs.getString("country"), rs.getString("registration_number"),
						rs.getString("tax_id"), rs.getString("address"), rs.getString("website"), rs.getString("email"), rs.getString("phone")),
				rs.getObject("created_by", UUID.class), instant(rs, "created_at"), instant(rs, "updated_at"));
	}

	public Optional<Partner> find(UUID id) {
		return jdbc.sql("SELECT * FROM partner WHERE id = :id").param("id", id).query(PartnerRepository::map).optional();
	}

	/** Locks the row for the rest of the transaction (two staff changing one partner at once). */
	public Optional<Partner> lock(UUID id) {
		return jdbc.sql("SELECT * FROM partner WHERE id = :id FOR UPDATE").param("id", id).query(PartnerRepository::map).optional();
	}

	public void insert(Partner p) {
		Partner.Company c = p.company();
		jdbc.sql("""
				INSERT INTO partner (id, status, kyc_status, legal_name, trade_name, country, registration_number, tax_id, address, website, email, phone,
				                     created_by, created_at, updated_at)
				VALUES (:id, :status, :kyc, :legal, :trade, :country, :reg, :tax, :address, :website, :email, :phone, :by, :at, :at)""")
			.param("id", p.id()).param("status", p.status()).param("kyc", p.kycStatus()).param("legal", c.legalName()).param("trade", c.tradeName())
			.param("country", c.country()).param("reg", c.registrationNumber()).param("tax", c.taxId()).param("address", c.address())
			.param("website", c.website()).param("email", c.email()).param("phone", c.phone()).param("by", p.createdBy()).param("at", ts(p.createdAt()))
			.update();
	}

	public void updateCompany(UUID id, Partner.Company c, Instant now) {
		jdbc.sql("""
				UPDATE partner SET legal_name = :legal, trade_name = :trade, country = :country, registration_number = :reg, tax_id = :tax,
				       address = :address, website = :website, email = :email, phone = :phone, updated_at = :now WHERE id = :id""")
			.param("id", id).param("legal", c.legalName()).param("trade", c.tradeName()).param("country", c.country()).param("reg", c.registrationNumber())
			.param("tax", c.taxId()).param("address", c.address()).param("website", c.website()).param("email", c.email()).param("phone", c.phone())
			.param("now", ts(now)).update();
	}

	public void setStatus(UUID id, String status, String reason, Instant now) {
		jdbc.sql("UPDATE partner SET status = :s, status_reason = :r, updated_at = :now WHERE id = :id")
			.param("id", id).param("s", status).param("r", reason).param("now", ts(now)).update();
	}

	public void setKyc(UUID id, String status, String note, UUID by, Instant now) {
		jdbc.sql("UPDATE partner SET kyc_status = :s, kyc_note = :n, kyc_decided_by = :by, kyc_decided_at = :now, updated_at = :now WHERE id = :id")
			.param("id", id).param("s", status).param("n", note).param("by", by).param("now", ts(now)).update();
	}

	public void touch(UUID id, Instant now) {
		jdbc.sql("UPDATE partner SET updated_at = :now WHERE id = :id").param("id", id).param("now", ts(now)).update();
	}

	/** Newest first; q matches the legal or trade name, the company email or an owner's name or email (case-insensitive). */
	public List<Partner> search(String status, String kyc, UUID appId, String q, Cursor cursor, int limit) {
		return jdbc.sql("""
				SELECT p.* FROM partner p
				WHERE (CAST(:status AS varchar) IS NULL OR p.status = CAST(:status AS varchar))
				  AND (CAST(:kyc AS varchar) IS NULL OR p.kyc_status = CAST(:kyc AS varchar))
				  AND (CAST(:app AS uuid) IS NULL OR EXISTS (SELECT 1 FROM partner_app pa WHERE pa.partner_id = p.id AND pa.app_id = CAST(:app AS uuid)))
				  AND (CAST(:q AS varchar) IS NULL OR p.legal_name ILIKE :like OR p.trade_name ILIKE :like OR p.email ILIKE :like
				       OR EXISTS (SELECT 1 FROM partner_member m WHERE m.partner_id = p.id AND m.status = 'ACTIVE' AND (m.name ILIKE :like OR m.email ILIKE :like)))
				  AND (CAST(:at AS timestamptz) IS NULL OR (p.created_at, p.id) < (CAST(:at AS timestamptz), CAST(:cid AS uuid)))
				ORDER BY p.created_at DESC, p.id DESC LIMIT :limit""")
			.param("status", status).param("kyc", kyc).param("app", appId == null ? null : appId.toString()).param("q", q).param("like", q == null ? null : "%" + q.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%")
			.param("at", cursor == null ? null : ts(cursor.at())).param("cid", cursor == null ? new UUID(-1L, -1L).toString() : cursor.id())
			.param("limit", limit).query(PartnerRepository::map).list();
	}

	// ---- apps ----

	public List<UUID> appIds(UUID partnerId) {
		return jdbc.sql("SELECT app_id FROM partner_app WHERE partner_id = :p ORDER BY linked_at").param("p", partnerId).query(UUID.class).list();
	}

	public Map<UUID, List<UUID>> appIds(List<UUID> partnerIds) {
		if (partnerIds.isEmpty()) {
			return Map.of();
		}
		return jdbc.sql("SELECT partner_id, app_id FROM partner_app WHERE partner_id IN (:ids) ORDER BY linked_at").param("ids", partnerIds)
			.query((rs, n) -> Map.entry(rs.getObject("partner_id", UUID.class), rs.getObject("app_id", UUID.class))).list().stream()
			.collect(Collectors.groupingBy(Map.Entry::getKey, Collectors.mapping(Map.Entry::getValue, Collectors.toList())));
	}

	public Optional<UUID> partnerOfApp(UUID appId) {
		return jdbc.sql("SELECT partner_id FROM partner_app WHERE app_id = :a").param("a", appId).query(UUID.class).optional();
	}

	public void linkApp(UUID partnerId, UUID appId, UUID by, Instant now) {
		jdbc.sql("INSERT INTO partner_app (app_id, partner_id, linked_by, linked_at) VALUES (:a, :p, :by, :now)")
			.param("a", appId).param("p", partnerId).param("by", by).param("now", ts(now)).update();
	}

	public boolean unlinkApp(UUID partnerId, UUID appId) {
		return jdbc.sql("DELETE FROM partner_app WHERE app_id = :a AND partner_id = :p").param("a", appId).param("p", partnerId).update() > 0;
	}

	public Map<UUID, Long> openRequestCounts(List<UUID> partnerIds) {
		if (partnerIds.isEmpty()) {
			return Map.of();
		}
		return jdbc.sql("SELECT partner_id, count(*) AS n FROM change_request WHERE status = 'PENDING' AND partner_id IN (:ids) GROUP BY partner_id")
			.param("ids", partnerIds).query((rs, n) -> Map.entry(rs.getObject("partner_id", UUID.class), rs.getLong("n"))).list().stream()
			.collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
	}

	public Map<UUID, Long> memberCounts(List<UUID> partnerIds) {
		if (partnerIds.isEmpty()) {
			return Map.of();
		}
		return jdbc.sql("SELECT partner_id, count(*) AS n FROM partner_member WHERE status = 'ACTIVE' AND partner_id IN (:ids) GROUP BY partner_id")
			.param("ids", partnerIds).query((rs, n) -> Map.entry(rs.getObject("partner_id", UUID.class), rs.getLong("n"))).list().stream()
			.collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
	}

}
