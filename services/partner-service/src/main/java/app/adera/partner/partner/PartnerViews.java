package app.adera.partner.partner;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import app.adera.partner.client.RegistryClient;
import app.adera.partner.common.ApiException;
import app.adera.partner.member.AccessService;
import app.adera.partner.member.Member;
import app.adera.partner.member.MemberRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * The Partner JSON: {id, status, statusReason, kycStatus, kycNote, company, owner, apps: [{appId, slug, name}], memberCount, openRequests,
 * createdAt, updatedAt}; the detail adds members, kyc and a documents summary. App names come from registry; if it does not answer, the
 * apps are listed with their ids only (the rest of the page still works).
 */
@Component
public class PartnerViews {

	private static final Logger log = LoggerFactory.getLogger(PartnerViews.class);

	private final PartnerRepository partners;
	private final MemberRepository members;
	private final AccessService access;
	private final RegistryClient registry;
	private final JdbcClient jdbc;

	public PartnerViews(PartnerRepository partners, MemberRepository members, AccessService access, RegistryClient registry, JdbcClient jdbc) {
		this.partners = partners;
		this.members = members;
		this.access = access;
		this.registry = registry;
		this.jdbc = jdbc;
	}

	public static Map<String, Object> company(Partner.Company c) {
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("legalName", c.legalName());
		out.put("tradeName", c.tradeName());
		out.put("country", c.country());
		out.put("registrationNumber", c.registrationNumber());
		out.put("taxId", c.taxId());
		out.put("address", c.address());
		out.put("website", c.website());
		out.put("email", c.email());
		out.put("phone", c.phone());
		return out;
	}

	public static Map<String, Object> person(Member m) {
		if (m == null) {
			return null;
		}
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("memberId", m.id());
		out.put("name", m.name());
		out.put("email", m.email());
		out.put("phone", m.phone());
		out.put("title", m.title());
		out.put("invitedAt", m.invitedAt());
		out.put("lastSignInAt", m.lastSignInAt());
		return out;
	}

	/** appId -> {appId, slug, name}; registry down -> slug and name null. */
	public Map<UUID, Map<String, Object>> appInfo(List<UUID> appIds) {
		Map<UUID, Map<String, Object>> out = new HashMap<>();
		List<RegistryClient.AppSummary> known = List.of();
		try {
			known = registry.apps(appIds);
		}
		catch (ApiException e) {
			log.warn("registry did not answer for app names: {}", e.code());
		}
		for (UUID id : appIds) {
			Map<String, Object> row = new LinkedHashMap<>();
			row.put("appId", id);
			row.put("slug", null);
			row.put("name", null);
			out.put(id, row);
		}
		for (RegistryClient.AppSummary a : known) {
			Map<String, Object> row = out.get(a.appId());
			if (row != null) {
				row.put("slug", a.slug());
				row.put("name", a.name());
				row.put("status", a.status());
				row.put("logoUrl", a.logoUrl());
			}
		}
		return out;
	}

	public List<Map<String, Object>> list(List<Partner> page) {
		List<UUID> ids = page.stream().map(Partner::id).toList();
		Map<UUID, List<UUID>> apps = partners.appIds(ids);
		Map<UUID, Map<String, Object>> info = appInfo(apps.values().stream().flatMap(List::stream).distinct().toList());
		Map<UUID, Member> owners = members.owners(ids);
		Map<UUID, Long> memberCounts = partners.memberCounts(ids);
		Map<UUID, Long> open = partners.openRequestCounts(ids);
		List<Map<String, Object>> out = new ArrayList<>();
		for (Partner p : page) {
			out.add(view(p, owners.get(p.id()), apps.getOrDefault(p.id(), List.of()).stream().map(info::get).toList(), memberCounts.getOrDefault(p.id(), 0L),
					open.getOrDefault(p.id(), 0L)));
		}
		return out;
	}

	public Map<String, Object> detail(Partner p) {
		Map<String, Object> out = list(List.of(p)).get(0);
		List<Map<String, Object>> team = new ArrayList<>();
		for (Member m : members.active(p.id())) {
			Map<String, Object> row = person(m);
			row.put("role", m.owner() ? "OWNER" : "MEMBER");
			List<Map<String, Object>> appRoles = new ArrayList<>();
			access.appsOf(m).forEach((app, role) -> appRoles.add(Map.of("appId", app, "role", role.name())));
			row.put("access", appRoles);
			team.add(row);
		}
		out.put("members", team);
		Map<String, Object> kyc = new LinkedHashMap<>();
		kyc.put("status", p.kycStatus());
		kyc.put("note", p.kycNote());
		kyc.put("decidedBy", p.kycDecidedBy());
		kyc.put("decidedAt", p.kycDecidedAt());
		out.put("kyc", kyc);
		Map<String, Object> docs = new LinkedHashMap<>();
		for (String s : List.of("REQUESTED", "UPLOADED", "APPROVED", "REJECTED")) {
			docs.put(s.toLowerCase(), 0L);
		}
		jdbc.sql("SELECT status, count(*) AS n FROM partner_document WHERE partner_id = :p GROUP BY status").param("p", p.id())
			.query((rs, n) -> docs.put(rs.getString("status").toLowerCase(), rs.getLong("n"))).list();
		out.put("documents", docs);
		return out;
	}

	private static Map<String, Object> view(Partner p, Member owner, List<Map<String, Object>> apps, long memberCount, long openRequests) {
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("id", p.id());
		out.put("status", p.status());
		out.put("statusReason", p.statusReason());
		out.put("kycStatus", p.kycStatus());
		out.put("kycNote", p.kycNote());
		out.put("company", company(p.company()));
		out.put("owner", person(owner));
		List<Map<String, Object>> appRows = new ArrayList<>();
		for (Map<String, Object> a : apps) {
			Map<String, Object> row = new LinkedHashMap<>();
			row.put("appId", a.get("appId"));
			row.put("slug", a.get("slug"));
			row.put("name", a.get("name"));
			appRows.add(row);
		}
		out.put("apps", appRows);
		out.put("memberCount", memberCount);
		out.put("openRequests", openRequests);
		out.put("createdAt", p.createdAt());
		out.put("updatedAt", p.updatedAt());
		return out;
	}

}
