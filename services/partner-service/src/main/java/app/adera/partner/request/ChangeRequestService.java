package app.adera.partner.request;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import app.adera.partner.auth.AppRole;
import app.adera.partner.auth.StaffActor;
import app.adera.partner.client.RegistryClient;
import app.adera.partner.common.ApiException;
import app.adera.partner.common.Cursor;
import app.adera.partner.common.Fields;
import app.adera.partner.member.Access;
import app.adera.partner.member.MemberAuditRepository;
import app.adera.partner.partner.PartnerRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * Change requests: a partner asks, staff approve or decline. The payload is checked when the request is filed, by registry-service with
 * exactly the rules the staff screens use (nothing is changed then); on approval registry applies it as the approving staff member. If
 * applying fails (the app changed meanwhile, for example), the request stays PENDING and staff get 409 apply_failed with the reason.
 */
@Service
public class ChangeRequestService {

	public static final Set<String> TYPES = Set.of("CAPABILITY_GRANT", "CAPABILITY_REVOKE", "NOTIFICATION_LIMITS", "ACTIVITY_SETTINGS",
			"PAYMENT_SETTINGS", "APP_URLS", "APP_IPS", "LISTING", "STATUS");
	private static final Set<String> STATUSES = Set.of("PENDING", "APPROVED", "DECLINED", "CANCELLED");

	public record Page(List<Map<String, Object>> items, String nextCursor) {
	}

	private final ChangeRequestRepository requests;
	private final PartnerRepository partners;
	private final RegistryClient registry;
	private final MemberAuditRepository memberAudit;
	private final JsonMapper mapper;
	private final TransactionTemplate tx;
	private final Clock clock;

	public ChangeRequestService(ChangeRequestRepository requests, PartnerRepository partners, RegistryClient registry, MemberAuditRepository memberAudit,
			JsonMapper mapper, PlatformTransactionManager txManager, Clock clock) {
		this.requests = requests;
		this.partners = partners;
		this.registry = registry;
		this.memberAudit = memberAudit;
		this.mapper = mapper;
		this.tx = new TransactionTemplate(txManager);
		this.clock = clock;
	}

	// ---------------------------------------------------------------- partner portal

	public Page listForPartner(Access access, String appId, String status, String cursor, int limit) {
		UUID app = uuid(appId, "appId");
		if (app != null) {
			access.role(app);
		}
		ChangeRequestRepository.Filter f = new ChangeRequestRepository.Filter(status(status, false), null, access.partner().id(), app, access.apps().keySet());
		return page(f, cursor, limit, false);
	}

	/** {appId, type, payload, message?} */
	@SuppressWarnings("unchecked")
	public Map<String, Object> create(Access access, Map<String, Object> body, String ip) {
		Map<String, String> errors = new LinkedHashMap<>();
		Fields.onlyKnown(body, Set.of("appId", "type", "payload", "message"), errors);
		UUID appId = null;
		try {
			appId = UUID.fromString(String.valueOf(body.get("appId")));
		}
		catch (IllegalArgumentException e) {
			errors.put("appId", "required: the app id");
		}
		String type = body.get("type") == null ? null : String.valueOf(body.get("type")).trim().toUpperCase(Locale.ROOT);
		if (type == null || !TYPES.contains(type)) {
			errors.put("type", "must be one of " + String.join(", ", TYPES.stream().sorted().toList()));
		}
		if (!(body.get("payload") instanceof Map<?, ?>)) {
			errors.put("payload", "required: an object with the change (see the request types)");
		}
		else if (mapper.writeValueAsBytes(body.get("payload")).length > 16_384) {
			errors.put("payload", "too large (max 16384 bytes)");
		}
		String message = Fields.text(body, "message", 1000, errors);
		Fields.throwIfAny(errors);
		access.require(appId, AppRole.REQUESTS_WRITE);
		Map<String, Object> payload = (Map<String, Object>) body.get("payload");
		registry.checkChange(appId, type, payload);
		Instant now = clock.instant();
		ChangeRequestRepository.Row row = new ChangeRequestRepository.Row(UUID.randomUUID(), access.partner().id(), appId, type, payload, "PENDING", message,
				null, null, null, null, access.member().id(), access.member().name(), now, now);
		UUID app = appId;
		tx.executeWithoutResult(s -> {
			requests.insert(row);
			memberAudit.record(access.member(), "request.create", "change_request", row.id().toString(), Map.of("appId", app.toString(), "type", type), ip);
		});
		return view(requests.find(row.id()).orElseThrow(), false);
	}

	public Map<String, Object> getForPartner(Access access, UUID id) {
		ChangeRequestRepository.Row r = mine(access, id);
		return view(r, false);
	}

	public Map<String, Object> cancel(Access access, UUID id, String ip) {
		ChangeRequestRepository.Row r = mine(access, id);
		access.require(r.appId(), AppRole.REQUESTS_WRITE);
		tx.executeWithoutResult(s -> {
			ChangeRequestRepository.Row locked = requests.lock(id).orElseThrow(ApiException::notFound);
			if (!locked.status().equals("PENDING")) {
				throw ApiException.conflict("not_pending");
			}
			requests.decide(id, "CANCELLED", null, null, clock.instant());
			memberAudit.record(access.member(), "request.cancel", "change_request", id.toString(), Map.of("appId", r.appId().toString(), "type", r.type()), ip);
		});
		return view(requests.find(id).orElseThrow(), false);
	}

	public Map<String, Object> partnerMessage(Access access, UUID id, Map<String, Object> body, String ip) {
		ChangeRequestRepository.Row r = mine(access, id);
		access.require(r.appId(), AppRole.REQUESTS_WRITE);
		String text = text(body);
		tx.executeWithoutResult(s -> {
			requests.addMessage(id, "PARTNER", access.member().id(), access.member().name(), text, clock.instant());
			memberAudit.record(access.member(), "request.message", "change_request", id.toString(), Map.of(), ip);
		});
		return view(requests.find(id).orElseThrow(), false);
	}

	private ChangeRequestRepository.Row mine(Access access, UUID id) {
		ChangeRequestRepository.Row r = requests.find(id).filter(x -> x.partnerId().equals(access.partner().id())).orElseThrow(ApiException::notFound);
		access.role(r.appId());
		return r;
	}

	// ---------------------------------------------------------------- staff

	public Page listForStaff(String status, String type, String partnerId, String appId, String cursor, int limit) {
		String t = type == null || type.isBlank() ? null : type.trim().toUpperCase(Locale.ROOT);
		if (t != null && !TYPES.contains(t)) {
			throw ApiException.validation("type", "must be one of " + String.join(", ", TYPES.stream().sorted().toList()));
		}
		ChangeRequestRepository.Filter f = new ChangeRequestRepository.Filter(status(status == null ? "PENDING" : status, true), t, uuid(partnerId, "partnerId"),
				uuid(appId, "appId"), null);
		return page(f, cursor, limit, true);
	}

	public Map<String, Object> getForStaff(UUID id) {
		return view(requests.find(id).orElseThrow(ApiException::notFound), true);
	}

	/** Applies the change through registry (as this staff member), then APPROVED. Failure: stays PENDING, 409 apply_failed. */
	public Map<String, Object> approve(UUID id, Map<String, Object> body, StaffActor actor) {
		Map<String, String> errors = new LinkedHashMap<>();
		Fields.onlyKnown(body, Set.of("note"), errors);
		String note = Fields.text(body, "note", 500, errors);
		Fields.throwIfAny(errors);
		ApiException failure = tx.execute(s -> {
			ChangeRequestRepository.Row r = requests.lock(id).orElseThrow(ApiException::notFound);
			if (!r.status().equals("PENDING")) {
				throw ApiException.conflict("not_pending");
			}
			try {
				registry.applyChange(r.appId(), r.type(), r.payload(), actor);
			}
			catch (ApiException e) {
				if (e.status() >= 500) {
					throw e;
				}
				Map<String, Object> detail = new LinkedHashMap<>();
				detail.put("reason", e.code());
				if (e.fields() != null) {
					detail.put("fields", e.fields());
				}
				detail.put("at", clock.instant().toString());
				requests.applyFailed(id, detail, clock.instant());
				Map<String, Object> fields = new LinkedHashMap<>();
				fields.put("reason", e.code());
				if (e.fields() != null) {
					e.fields().forEach((k, v) -> fields.put(k, v));
				}
				return new ApiException(409, "apply_failed", fields);
			}
			requests.decide(id, "APPROVED", note, actor.id(), clock.instant());
			Map<String, Object> meta = new LinkedHashMap<>();
			meta.put("partnerId", r.partnerId().toString());
			meta.put("appId", r.appId().toString());
			meta.put("type", r.type());
			meta.put("payload", r.payload());
			meta.put("note", note);
			registry.audit(actor, "partner_request.approve", "partner_request", id.toString(), meta);
			return null;
		});
		if (failure != null) {
			throw failure;
		}
		return getForStaff(id);
	}

	/** {reason}: 3 to 500 characters, shown to the partner. */
	public Map<String, Object> decline(UUID id, Map<String, Object> body, StaffActor actor) {
		Map<String, String> errors = new LinkedHashMap<>();
		Fields.onlyKnown(body, Set.of("reason"), errors);
		String reason = Fields.text(body, "reason", 500, errors);
		if ((reason == null || reason.length() < 3) && !errors.containsKey("reason")) {
			errors.put("reason", "required: why (3-500 characters); the partner sees it");
		}
		Fields.throwIfAny(errors);
		tx.executeWithoutResult(s -> {
			ChangeRequestRepository.Row r = requests.lock(id).orElseThrow(ApiException::notFound);
			if (!r.status().equals("PENDING")) {
				throw ApiException.conflict("not_pending");
			}
			requests.decide(id, "DECLINED", reason, actor.id(), clock.instant());
			Map<String, Object> meta = new LinkedHashMap<>();
			meta.put("partnerId", r.partnerId().toString());
			meta.put("appId", r.appId().toString());
			meta.put("type", r.type());
			meta.put("reason", reason);
			registry.audit(actor, "partner_request.decline", "partner_request", id.toString(), meta);
		});
		return getForStaff(id);
	}

	public Map<String, Object> staffMessage(UUID id, Map<String, Object> body, StaffActor actor) {
		requests.find(id).orElseThrow(ApiException::notFound);
		String text = text(body);
		tx.executeWithoutResult(s -> {
			requests.addMessage(id, "STAFF", actor.id(), "Adera", text, clock.instant());
			registry.audit(actor, "partner_request.message", "partner_request", id.toString(), Map.of("length", text.length()));
		});
		return getForStaff(id);
	}

	// ---------------------------------------------------------------- shared

	private Page page(ChangeRequestRepository.Filter f, String cursor, int limit, boolean staff) {
		int size = Math.max(1, Math.min(limit, 100));
		List<ChangeRequestRepository.Row> rows = requests.search(f, Cursor.parse(cursor), size + 1);
		String next = null;
		if (rows.size() > size) {
			rows = rows.subList(0, size);
			ChangeRequestRepository.Row last = rows.get(size - 1);
			next = new Cursor(last.createdAt(), last.id().toString()).encode();
		}
		List<Map<String, Object>> items = new ArrayList<>();
		for (ChangeRequestRepository.Row r : rows) {
			items.add(view(r, staff));
		}
		return new Page(items, next);
	}

	private Map<String, Object> view(ChangeRequestRepository.Row r, boolean staff) {
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("id", r.id());
		out.put("partnerId", r.partnerId());
		out.put("appId", r.appId());
		out.put("type", r.type());
		out.put("payload", r.payload());
		out.put("status", r.status());
		out.put("message", r.message());
		out.put("decisionReason", r.decisionReason());
		out.put("decidedBy", staff ? r.decidedBy() : (r.decidedBy() == null ? null : "Adera"));
		out.put("decidedAt", r.decidedAt());
		out.put("createdBy", Map.of("memberId", r.createdBy(), "name", r.createdByName()));
		out.put("createdAt", r.createdAt());
		out.put("updatedAt", r.updatedAt());
		if (staff) {
			out.put("applyError", r.applyError());
			Map<String, Object> partner = new LinkedHashMap<>();
			partners.find(r.partnerId()).ifPresent(p -> {
				partner.put("id", p.id());
				partner.put("legalName", p.company().legalName());
				partner.put("tradeName", p.company().tradeName());
				partner.put("status", p.status());
				out.put("partnerName", p.company().tradeName() != null ? p.company().tradeName() : p.company().legalName());
			});
			out.put("partner", partner);
		}
		List<Map<String, Object>> messages = requests.messages(r.id());
		if (!staff) {
			messages.forEach(m -> {
				if ("STAFF".equals(m.get("from"))) {
					m.remove("authorId");
				}
			});
		}
		out.put("messages", messages);
		return out;
	}

	private static String text(Map<String, Object> body) {
		Map<String, String> errors = new LinkedHashMap<>();
		Fields.onlyKnown(body, Set.of("text"), errors);
		String text = Fields.required(body, "text", 2000, errors);
		Fields.throwIfAny(errors);
		return text;
	}

	private static String status(String raw, boolean allowAny) {
		if (raw == null || raw.isBlank()) {
			return null;
		}
		String s = raw.trim().toUpperCase(Locale.ROOT);
		if (allowAny && s.equals("ANY")) {
			return null;
		}
		if (!STATUSES.contains(s)) {
			throw ApiException.validation("status", "must be PENDING, APPROVED, DECLINED or CANCELLED" + (allowAny ? " (or ANY)" : ""));
		}
		return s;
	}

	static UUID uuid(String raw, String field) {
		if (raw == null || raw.isBlank()) {
			return null;
		}
		try {
			return UUID.fromString(raw.trim());
		}
		catch (IllegalArgumentException e) {
			throw ApiException.validation(field, "must be an id");
		}
	}

}
