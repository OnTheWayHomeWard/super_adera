package app.adera.partner.partner;

import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

import app.adera.partner.auth.KratosClient;
import app.adera.partner.auth.StaffActor;
import app.adera.partner.client.Mailer;
import app.adera.partner.client.RegistryClient;
import app.adera.partner.common.ApiException;
import app.adera.partner.common.Cursor;
import app.adera.partner.common.Fields;
import app.adera.partner.member.Member;
import app.adera.partner.member.MemberRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Staff side of partners: create a partner with its owner, edit the company, KYC status, suspend, replace the owner, link apps.
 * Every change is written to the central audit log in the same step (if the log cannot be written, the change is undone).
 * Kratos is called outside the database transaction; an identity created for a change that then fails is deleted again.
 */
@Service
public class PartnerService {

	private static final Logger log = LoggerFactory.getLogger(PartnerService.class);
	private static final Set<String> STATUSES = Set.of("ACTIVE", "SUSPENDED");
	private static final Set<String> KYC = Set.of("PENDING", "VERIFIED", "REJECTED");

	private final PartnerRepository partners;
	private final MemberRepository members;
	private final KratosClient kratos;
	private final RegistryClient registry;
	private final Mailer mailer;
	private final TransactionTemplate tx;
	private final Clock clock;

	public PartnerService(PartnerRepository partners, MemberRepository members, KratosClient kratos, RegistryClient registry, Mailer mailer,
			PlatformTransactionManager txManager, Clock clock) {
		this.partners = partners;
		this.members = members;
		this.kratos = kratos;
		this.registry = registry;
		this.mailer = mailer;
		this.tx = new TransactionTemplate(txManager);
		this.clock = clock;
	}

	public Partner get(UUID id) {
		return partners.find(id).orElseThrow(ApiException::notFound);
	}

	public record Page(List<Partner> items, String nextCursor) {
	}

	/** Newest first; filters: status, kycStatus, appId (the partner running that app), q (names and emails). */
	public Page list(String status, String kycStatus, String appId, String q, String cursor, int limit) {
		String s = status == null || status.isBlank() ? null : status.trim().toUpperCase(Locale.ROOT);
		if (s != null && !STATUSES.contains(s)) {
			throw ApiException.validation("status", "must be ACTIVE or SUSPENDED");
		}
		String kyc = kycStatus == null || kycStatus.isBlank() ? null : kycStatus.trim().toUpperCase(Locale.ROOT);
		if (kyc != null && !KYC.contains(kyc)) {
			throw ApiException.validation("kycStatus", "must be PENDING, VERIFIED or REJECTED");
		}
		UUID app = null;
		if (appId != null && !appId.isBlank()) {
			try {
				app = UUID.fromString(appId.trim());
			}
			catch (IllegalArgumentException e) {
				throw ApiException.validation("appId", "must be an app id");
			}
		}
		String query = q == null || q.isBlank() ? null : q.trim();
		int size = Math.max(1, Math.min(limit, 100));
		List<Partner> rows = partners.search(s, kyc, app, query, Cursor.parse(cursor), size + 1);
		String next = null;
		if (rows.size() > size) {
			rows = rows.subList(0, size);
			Partner last = rows.get(size - 1);
			next = new Cursor(last.createdAt(), last.id().toString()).encode();
		}
		return new Page(rows, next);
	}

	/** {company: {...}, owner: {name, email, phone?, title?}}: the partner, its owner's Kratos identity, and the invitation email. */
	@SuppressWarnings("unchecked")
	public Partner create(Map<String, Object> body, StaffActor actor) {
		Map<String, String> errors = new LinkedHashMap<>();
		Fields.onlyKnown(body, Set.of("company", "owner"), errors);
		if (!(body.get("company") instanceof Map<?, ?>)) {
			errors.put("company", "required: {legalName, country, ...}");
		}
		if (!(body.get("owner") instanceof Map<?, ?>)) {
			errors.put("owner", "required: {name, email, phone?, title?}");
		}
		Fields.throwIfAny(errors);
		// both parts are checked before answering, so every problem comes back at once
		Map<String, Object> all = new LinkedHashMap<>();
		Partner.Company parsedCompany = null;
		PersonRules parsedOwner = null;
		try {
			parsedCompany = prefixed("company.", () -> CompanyRules.merge(null, (Map<String, Object>) body.get("company"), CompanyRules.FIELDS));
		}
		catch (ApiException e) {
			all.putAll(e.fields());
		}
		try {
			parsedOwner = prefixed("owner.", () -> PersonRules.parse((Map<String, Object>) body.get("owner"), Set.of()));
		}
		catch (ApiException e) {
			all.putAll(e.fields());
		}
		if (!all.isEmpty()) {
			throw new ApiException(400, "validation_failed", all);
		}
		Partner.Company company = parsedCompany;
		PersonRules owner = parsedOwner;
		Instant now = clock.instant();
		Partner partner = new Partner(UUID.randomUUID(), "ACTIVE", null, "PENDING", null, null, null, company, actor.id(), now, now);
		UUID identity = kratos.createIdentity(owner.email(), owner.name(), owner.phone());
		Member member = new Member(UUID.randomUUID(), partner.id(), identity, owner.email(), owner.name(), owner.phone(), owner.title(), true, "ACTIVE",
				null, null, now, now);
		try {
			tx.executeWithoutResult(s -> {
				partners.insert(partner);
				members.insert(member, actor.id(), null);
				Map<String, Object> meta = new LinkedHashMap<>();
				meta.put("legalName", company.legalName());
				meta.put("country", company.country());
				meta.put("ownerMemberId", member.id().toString());
				meta.put("ownerEmail", owner.email());
				registry.audit(actor, "partner.create", "partner", partner.id().toString(), meta);
			});
		}
		catch (RuntimeException e) {
			kratos.deleteIdentity(identity);
			throw e;
		}
		invite(member, company, true);
		return get(partner.id());
	}

	/** Partial update of the company fields (absent = unchanged, null = cleared; legalName and country cannot be cleared). */
	public Partner update(UUID id, Map<String, Object> body, StaffActor actor) {
		tx.executeWithoutResult(s -> {
			Partner p = partners.lock(id).orElseThrow(ApiException::notFound);
			Partner.Company merged = CompanyRules.merge(p.company(), body, CompanyRules.FIELDS);
			partners.updateCompany(id, merged, clock.instant());
			registry.audit(actor, "partner.update", "partner", id.toString(), Map.of("fields", List.copyOf(body.keySet())));
		});
		return get(id);
	}

	/** Suspended: every member is signed out and the gateway refuses them (401 suspended) until unsuspended. */
	public Partner setSuspended(UUID id, boolean suspend, Map<String, Object> body, StaffActor actor) {
		Map<String, String> errors = new LinkedHashMap<>();
		Fields.onlyKnown(body, Set.of("reason"), errors);
		String reason = Fields.text(body, "reason", 500, errors);
		if (suspend && (reason == null || reason.length() < 3) && !errors.containsKey("reason")) {
			errors.put("reason", "required: why (3-500 characters)");
		}
		Fields.throwIfAny(errors);
		List<Member> team = tx.execute(s -> {
			Partner p = partners.lock(id).orElseThrow(ApiException::notFound);
			String target = suspend ? "SUSPENDED" : "ACTIVE";
			if (p.status().equals(target)) {
				throw ApiException.conflict(suspend ? "already_suspended" : "not_suspended");
			}
			partners.setStatus(id, target, reason, clock.instant());
			Map<String, Object> meta = new LinkedHashMap<>();
			meta.put("reason", reason);
			registry.audit(actor, suspend ? "partner.suspend" : "partner.unsuspend", "partner", id.toString(), meta);
			return members.active(id);
		});
		if (suspend) {
			for (Member m : team) {
				try {
					kratos.revokeSessions(m.identityId());
				}
				catch (ApiException e) {
					log.warn("could not sign out member {} of suspended partner {} (the gateway refuses them anyway)", m.id(), id);
				}
			}
		}
		return get(id);
	}

	public Partner setKyc(UUID id, Map<String, Object> body, StaffActor actor) {
		Map<String, String> errors = new LinkedHashMap<>();
		Fields.onlyKnown(body, Set.of("status", "note"), errors);
		String status = body.get("status") == null ? null : String.valueOf(body.get("status")).trim().toUpperCase(Locale.ROOT);
		if (status == null || !KYC.contains(status)) {
			errors.put("status", "must be PENDING, VERIFIED or REJECTED");
		}
		String note = Fields.text(body, "note", 1000, errors);
		if ("REJECTED".equals(status) && note == null && !errors.containsKey("note")) {
			errors.put("note", "required when rejecting: what is wrong or missing");
		}
		Fields.throwIfAny(errors);
		tx.executeWithoutResult(s -> {
			Partner p = partners.lock(id).orElseThrow(ApiException::notFound);
			partners.setKyc(id, status, note, actor.id(), clock.instant());
			Map<String, Object> meta = new LinkedHashMap<>();
			meta.put("from", p.kycStatus());
			meta.put("to", status);
			meta.put("note", note);
			registry.audit(actor, "partner.kyc", "partner", id.toString(), meta);
		});
		return get(id);
	}

	/**
	 * Replaces the owner. The old owner is removed (signed out, their sign-in deleted). If the new owner's email is an active member of
	 * this partner, that member becomes the owner (their per-app roles are dropped: the owner has every app); otherwise a new person is
	 * invited.
	 */
	public Partner changeOwner(UUID id, Map<String, Object> body, StaffActor actor) {
		PersonRules person = PersonRules.parse(body, Set.of());
		Partner partner = get(id);
		Member existing = members.activeByEmail(person.email()).stream().filter(m -> m.partnerId().equals(id)).findFirst().orElse(null);
		if (existing == null && !members.activeByEmail(person.email()).isEmpty()) {
			throw new ApiException(409, "email_taken", Map.of("email", "this person is already a member of another partner"));
		}
		if (existing != null && existing.owner()) {
			throw ApiException.conflict("already_owner");
		}
		Instant now = clock.instant();
		UUID newIdentity = existing == null ? kratos.createIdentity(person.email(), person.name(), person.phone()) : null;
		Member newOwner = existing != null ? existing
				: new Member(UUID.randomUUID(), id, newIdentity, person.email(), person.name(), person.phone(), person.title(), true, "ACTIVE", null, null, now, now);
		Member oldOwner;
		try {
			oldOwner = tx.execute(s -> {
				partners.lock(id).orElseThrow(ApiException::notFound);
				Member old = members.owner(id).orElse(null);
				if (old != null) {
					members.remove(old.id(), now);
				}
				if (existing != null) {
					members.makeOwner(existing.id(), now);
				}
				else {
					members.insert(newOwner, actor.id(), null);
				}
				partners.touch(id, now);
				Map<String, Object> meta = new LinkedHashMap<>();
				meta.put("oldOwnerMemberId", old == null ? null : old.id().toString());
				meta.put("newOwnerMemberId", newOwner.id().toString());
				meta.put("newOwnerEmail", person.email());
				registry.audit(actor, "partner.owner_change", "partner", id.toString(), meta);
				return old;
			});
		}
		catch (RuntimeException e) {
			if (newIdentity != null) {
				kratos.deleteIdentity(newIdentity);
			}
			throw e;
		}
		if (oldOwner != null) {
			deleteSignIn(oldOwner);
		}
		if (existing == null) {
			invite(newOwner, partner.company(), true);
		}
		return get(id);
	}

	public Partner resendOwnerInvite(UUID id, StaffActor actor) {
		Partner p = get(id);
		Member owner = members.owner(id).orElseThrow(() -> ApiException.conflict("no_owner"));
		if (!invite(owner, p.company(), true)) {
			throw new ApiException(503, "email_unavailable");
		}
		tx.executeWithoutResult(s -> registry.audit(actor, "partner.owner_invite", "partner", id.toString(), Map.of("memberId", owner.id().toString())));
		return get(id);
	}

	/** An app belongs to at most one partner: 409 app_taken when another has it. Linking it again to the same partner changes nothing. */
	public Partner linkApp(UUID id, UUID appId, StaffActor actor) {
		get(id);
		registry.app(appId).orElseThrow(ApiException::notFound);
		tx.executeWithoutResult(s -> {
			partners.lock(id).orElseThrow(ApiException::notFound);
			UUID current = partners.partnerOfApp(appId).orElse(null);
			if (id.equals(current)) {
				return;
			}
			if (current != null) {
				throw new ApiException(409, "app_taken", Map.of("partnerId", current.toString()));
			}
			partners.linkApp(id, appId, actor.id(), clock.instant());
			partners.touch(id, clock.instant());
			registry.audit(actor, "partner.app_link", "partner", id.toString(), Map.of("appId", appId.toString()));
		});
		return get(id);
	}

	/** Members lose their access to the app with it (their roles in other apps stay). */
	public Partner unlinkApp(UUID id, UUID appId, StaffActor actor) {
		tx.executeWithoutResult(s -> {
			partners.lock(id).orElseThrow(ApiException::notFound);
			if (!partners.unlinkApp(id, appId)) {
				throw ApiException.notFound();
			}
			partners.touch(id, clock.instant());
			registry.audit(actor, "partner.app_unlink", "partner", id.toString(), Map.of("appId", appId.toString()));
		});
		return get(id);
	}

	/** Sends the invitation and records when; false if the email could not be handed over. */
	public boolean invite(Member member, Partner.Company company, boolean owner) {
		String companyName = company.tradeName() != null ? company.tradeName() : company.legalName();
		boolean sent = mailer.invite(member.email(), member.name(), companyName, owner);
		if (sent) {
			members.invited(member.id(), clock.instant());
		}
		return sent;
	}

	/** Signs the person out and deletes their Kratos identity (so the address can be invited again later). Best effort. */
	public void deleteSignIn(Member member) {
		try {
			kratos.revokeSessions(member.identityId());
			kratos.deleteIdentity(member.identityId());
		}
		catch (ApiException e) {
			log.warn("could not delete the sign-in of removed member {}: {}", member.id(), e.code());
		}
	}

	/** Runs a validation and puts a prefix on its field names (company.legalName, owner.email ...). */
	private static <T> T prefixed(String prefix, Supplier<T> parse) {
		try {
			return parse.get();
		}
		catch (ApiException e) {
			if (e.fields() == null) {
				throw e;
			}
			Map<String, Object> fields = new LinkedHashMap<>();
			e.fields().forEach((k, v) -> fields.put(prefix + k, v));
			throw new ApiException(e.status(), e.code(), fields);
		}
	}

}
