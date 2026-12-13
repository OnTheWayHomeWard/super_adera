package app.adera.partner.member;

import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import app.adera.partner.auth.AppRole;
import app.adera.partner.auth.KratosClient;
import app.adera.partner.common.ApiException;
import app.adera.partner.common.Fields;
import app.adera.partner.partner.PartnerRepository;
import app.adera.partner.partner.PartnerService;
import app.adera.partner.partner.PersonRules;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** The owner manages their own team: no limit on members, a role per member and per app. Logged in the partner's activity log. */
@Service
public class TeamService {

	private final MemberRepository members;
	private final PartnerRepository partners;
	private final PartnerService partnerService;
	private final KratosClient kratos;
	private final MemberAuditRepository audit;
	private final AccessService accessService;
	private final TransactionTemplate tx;
	private final Clock clock;

	public TeamService(MemberRepository members, PartnerRepository partners, PartnerService partnerService, KratosClient kratos,
			MemberAuditRepository audit, AccessService accessService, PlatformTransactionManager txManager, Clock clock) {
		this.members = members;
		this.partners = partners;
		this.partnerService = partnerService;
		this.kratos = kratos;
		this.audit = audit;
		this.accessService = accessService;
		this.tx = new TransactionTemplate(txManager);
		this.clock = clock;
	}

	public List<Member> list(Access access) {
		access.requireOwner();
		return members.active(access.partner().id());
	}

	/** {name, email, phone?, title?, access: [{appId, role}]} */
	public Member add(Access access, Map<String, Object> body, String ip) {
		access.requireOwner();
		PersonRules person = PersonRules.parse(body, Set.of("access"));
		Map<UUID, AppRole> apps = parseAccess(access, body.get("access"), true);
		Instant now = clock.instant();
		UUID identity = kratos.createIdentity(person.email(), person.name(), person.phone());
		Member member = new Member(UUID.randomUUID(), access.partner().id(), identity, person.email(), person.name(), person.phone(), person.title(), false,
				"ACTIVE", null, null, now, now);
		try {
			tx.executeWithoutResult(s -> {
				members.insert(member, null, access.member().id());
				members.replaceAccess(member.id(), apps, now);
				audit.record(access.member(), "team.add", "member", member.id().toString(), Map.of("email", person.email(), "access", describe(apps)), ip);
			});
		}
		catch (RuntimeException e) {
			kratos.deleteIdentity(identity);
			throw e;
		}
		partnerService.invite(member, access.partner().company(), false);
		return members.find(member.id()).orElseThrow();
	}

	/** {name?, phone?, title?, access?}: absent = unchanged. The owner's own entry is not edited here (staff replace an owner). */
	public Member update(Access access, UUID memberId, Map<String, Object> body, String ip) {
		access.requireOwner();
		Member m = teamMember(access, memberId);
		Map<String, String> errors = new LinkedHashMap<>();
		Fields.onlyKnown(body, Set.of("name", "phone", "title", "access"), errors);
		String name = body.containsKey("name") ? Fields.required(body, "name", 150, errors) : m.name();
		String phone = body.containsKey("phone") ? Fields.phone(body, "phone", errors) : m.phone();
		String title = body.containsKey("title") ? Fields.text(body, "title", 100, errors) : m.title();
		Fields.throwIfAny(errors);
		Map<UUID, AppRole> apps = body.containsKey("access") ? parseAccess(access, body.get("access"), true) : null;
		Instant now = clock.instant();
		tx.executeWithoutResult(s -> {
			members.update(m.id(), name, phone, title, now);
			if (apps != null) {
				members.replaceAccess(m.id(), apps, now);
			}
			Map<String, Object> meta = new LinkedHashMap<>();
			meta.put("fields", List.copyOf(body.keySet()));
			if (apps != null) {
				meta.put("access", describe(apps));
			}
			audit.record(access.member(), "team.update", "member", m.id().toString(), meta, ip);
		});
		if (!name.equals(m.name()) || !java.util.Objects.equals(phone, m.phone())) {
			kratos.updateTraits(m.identityId(), m.email(), name, phone);
		}
		return members.find(m.id()).orElseThrow();
	}

	/** Removed: signed out everywhere at once, their sign-in deleted, their access gone. */
	public void remove(Access access, UUID memberId, String ip) {
		access.requireOwner();
		Member m = teamMember(access, memberId);
		tx.executeWithoutResult(s -> {
			members.remove(m.id(), clock.instant());
			audit.record(access.member(), "team.remove", "member", m.id().toString(), Map.of("email", m.email()), ip);
		});
		partnerService.deleteSignIn(m);
	}

	public void resendInvite(Access access, UUID memberId, String ip) {
		access.requireOwner();
		Member m = teamMember(access, memberId);
		if (!partnerService.invite(m, access.partner().company(), false)) {
			throw new ApiException(503, "email_unavailable");
		}
		tx.executeWithoutResult(s -> audit.record(access.member(), "team.invite", "member", m.id().toString(), Map.of(), ip));
	}

	public Map<UUID, AppRole> accessOf(Member m) {
		return accessService.appsOf(m);
	}

	private Member teamMember(Access access, UUID memberId) {
		Member m = members.find(memberId).filter(Member::active).filter(x -> x.partnerId().equals(access.partner().id())).orElseThrow(ApiException::notFound);
		if (m.owner()) {
			throw ApiException.conflict("owner_not_editable");
		}
		return m;
	}

	/** [{appId, role}]: every app must be one of the partner's, each once; roles MANAGER, DEVELOPER, FINANCE or VIEWER. */
	private Map<UUID, AppRole> parseAccess(Access access, Object raw, boolean required) {
		if (raw == null && !required) {
			return Map.of();
		}
		if (!(raw instanceof List<?> list)) {
			throw ApiException.validation("access", "required: a list like [{\"appId\": \"...\", \"role\": \"DEVELOPER\"}] (may be empty)");
		}
		Set<UUID> partnerApps = Set.copyOf(partners.appIds(access.partner().id()));
		Map<UUID, AppRole> out = new LinkedHashMap<>();
		for (int i = 0; i < list.size(); i++) {
			String field = "access[" + i + "]";
			if (!(list.get(i) instanceof Map<?, ?> item)) {
				throw ApiException.validation(field, "must be {appId, role}");
			}
			UUID appId;
			try {
				appId = UUID.fromString(String.valueOf(item.get("appId")));
			}
			catch (IllegalArgumentException e) {
				throw ApiException.validation(field + ".appId", "must be an app id");
			}
			if (!partnerApps.contains(appId)) {
				throw ApiException.validation(field + ".appId", "is not one of your apps");
			}
			AppRole role = AppRole.parseMemberRole(item.get("role"));
			if (role == null) {
				throw ApiException.validation(field + ".role", "must be MANAGER, DEVELOPER, FINANCE or VIEWER");
			}
			if (out.put(appId, role) != null) {
				throw ApiException.validation(field + ".appId", "is listed twice");
			}
		}
		return out;
	}

	private static List<Map<String, String>> describe(Map<UUID, AppRole> apps) {
		return apps.entrySet().stream().map(e -> Map.of("appId", e.getKey().toString(), "role", e.getValue().name())).toList();
	}

}
