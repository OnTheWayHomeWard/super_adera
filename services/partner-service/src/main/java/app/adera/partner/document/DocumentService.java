package app.adera.partner.document;

import java.io.IOException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import app.adera.partner.auth.StaffActor;
import app.adera.partner.client.RegistryClient;
import app.adera.partner.common.ApiException;
import app.adera.partner.config.PartnerProperties;
import app.adera.partner.member.Access;
import app.adera.partner.member.MemberAuditRepository;
import app.adera.partner.partner.PartnerRepository;
import app.adera.partner.storage.DocumentStorage;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.databind.json.JsonMapper;

/**
 * KYC documents. Staff upload documents themselves, or REQUEST one of a type (a slot the owner sees and fills from the portal); staff
 * then approve or reject each file. Files: PDF, PNG or JPEG (checked by their content, not their name), at most 10 MB, in the private
 * documents bucket; downloads are 5-minute presigned links.
 */
@Service
public class DocumentService {

	public record StoredFile(byte[] bytes, String contentType, String extension, String fileName) {
	}

	private final JdbcClient jdbc;
	private final JsonMapper mapper;
	private final PartnerRepository partners;
	private final DocumentTypeService types;
	private final DocumentStorage storage;
	private final RegistryClient registry;
	private final MemberAuditRepository memberAudit;
	private final PartnerProperties props;
	private final TransactionTemplate tx;
	private final Clock clock;

	public DocumentService(JdbcClient jdbc, JsonMapper mapper, PartnerRepository partners, DocumentTypeService types, DocumentStorage storage,
			RegistryClient registry, MemberAuditRepository memberAudit, PartnerProperties props, PlatformTransactionManager txManager, Clock clock) {
		this.jdbc = jdbc;
		this.mapper = mapper;
		this.partners = partners;
		this.types = types;
		this.storage = storage;
		this.registry = registry;
		this.memberAudit = memberAudit;
		this.props = props;
		this.tx = new TransactionTemplate(txManager);
		this.clock = clock;
	}

	@SuppressWarnings("unchecked")
	private Map<String, Object> map(ResultSet rs, boolean staff) throws SQLException {
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("id", rs.getObject("id", UUID.class));
		out.put("partnerId", rs.getObject("partner_id", UUID.class));
		UUID typeId = rs.getObject("document_type_id", UUID.class);
		out.put("documentTypeId", typeId);
		String typeName = rs.getString("type_name");
		out.put("documentType", typeId == null ? null : Map.of("id", typeId, "name", mapper.readValue(typeName, Map.class)));
		out.put("title", rs.getString("title"));
		out.put("status", rs.getString("status"));
		out.put("requestNote", rs.getString("request_note"));
		out.put("reviewNote", rs.getString("review_note"));
		boolean hasFile = rs.getString("file_key") != null;
		out.put("hasFile", hasFile);
		out.put("fileName", rs.getString("file_name"));
		out.put("contentType", rs.getString("content_type"));
		long size = rs.getLong("size_bytes");
		out.put("sizeBytes", rs.wasNull() ? null : size);
		out.put("requestedAt", ts(rs, "requested_at"));
		out.put("uploadedAt", ts(rs, "uploaded_at"));
		out.put("uploadedBy", rs.getObject("uploaded_by_staff") != null ? "STAFF" : rs.getObject("uploaded_by_member") != null ? "PARTNER" : null);
		out.put("reviewedAt", ts(rs, "reviewed_at"));
		if (staff) {
			out.put("requestedBy", rs.getObject("requested_by", UUID.class));
			out.put("uploadedByStaff", rs.getObject("uploaded_by_staff", UUID.class));
			out.put("uploadedByMember", rs.getObject("uploaded_by_member", UUID.class));
			out.put("reviewedBy", rs.getObject("reviewed_by", UUID.class));
		}
		out.put("createdAt", ts(rs, "created_at"));
		out.put("updatedAt", ts(rs, "updated_at"));
		return out;
	}

	private static Instant ts(ResultSet rs, String c) throws SQLException {
		Timestamp t = rs.getTimestamp(c);
		return t == null ? null : t.toInstant();
	}

	private static final String SELECT = "SELECT d.*, t.name::text AS type_name FROM partner_document d LEFT JOIN document_type t ON t.id = d.document_type_id ";

	/** Requested slots first (they wait for the partner), then the newest. */
	public List<Map<String, Object>> list(UUID partnerId, boolean staff) {
		partners.find(partnerId).orElseThrow(ApiException::notFound);
		return jdbc.sql(SELECT + "WHERE d.partner_id = :p ORDER BY (d.status = 'REQUESTED') DESC, d.created_at DESC")
			.param("p", partnerId).query((rs, n) -> map(rs, staff)).list();
	}

	public Map<String, Object> get(UUID partnerId, UUID id, boolean staff) {
		return jdbc.sql(SELECT + "WHERE d.partner_id = :p AND d.id = :id").param("p", partnerId).param("id", id).query((rs, n) -> map(rs, staff)).optional()
			.orElseThrow(ApiException::notFound);
	}

	/** Staff upload: multipart file + title (or a document type, whose name is then the title). */
	public Map<String, Object> staffUpload(UUID partnerId, MultipartFile file, String title, UUID typeId, StaffActor actor) {
		partners.find(partnerId).orElseThrow(ApiException::notFound);
		String resolved = title(title, typeId);
		StoredFile f = read(file);
		UUID id = UUID.randomUUID();
		String key = DocumentStorage.key(partnerId, id, UUID.randomUUID(), f.extension());
		storage.put(key, f.bytes(), f.contentType());
		Instant now = clock.instant();
		try {
			tx.executeWithoutResult(s -> {
				jdbc.sql("""
						INSERT INTO partner_document (id, partner_id, document_type_id, title, status, file_key, file_name, content_type, size_bytes,
						                              uploaded_by_staff, uploaded_at, created_at, updated_at)
						VALUES (:id, :p, :type, :title, 'UPLOADED', :key, :name, :ct, :size, :by, :now, :now, :now)""")
					.param("id", id).param("p", partnerId).param("type", typeId).param("title", resolved).param("key", key).param("name", f.fileName())
					.param("ct", f.contentType()).param("size", (long) f.bytes().length).param("by", actor.id()).param("now", Timestamp.from(now)).update();
				registry.audit(actor, "partner.document_upload", "partner", partnerId.toString(), meta(id, resolved, f));
			});
		}
		catch (RuntimeException e) {
			storage.delete(key);
			throw e;
		}
		return get(partnerId, id, true);
	}

	/** Staff ask the partner for a document of this (active) type: a REQUESTED slot the owner fills from the portal. */
	public Map<String, Object> request(UUID partnerId, Map<String, Object> body, StaffActor actor) {
		partners.find(partnerId).orElseThrow(ApiException::notFound);
		Map<String, String> errors = new LinkedHashMap<>();
		app.adera.partner.common.Fields.onlyKnown(body, java.util.Set.of("documentTypeId", "note"), errors);
		UUID typeId = null;
		try {
			typeId = UUID.fromString(String.valueOf(body.get("documentTypeId")));
		}
		catch (IllegalArgumentException e) {
			errors.put("documentTypeId", "required: the id of a document type");
		}
		String note = app.adera.partner.common.Fields.text(body, "note", 500, errors);
		app.adera.partner.common.Fields.throwIfAny(errors);
		Map<String, Object> type = types.find(typeId).orElseThrow(() -> ApiException.validation("documentTypeId", "unknown document type"));
		if (!Boolean.TRUE.equals(type.get("active"))) {
			throw ApiException.validation("documentTypeId", "this document type is switched off");
		}
		String title = String.valueOf(((Map<?, ?>) type.get("name")).get("en"));
		UUID id = UUID.randomUUID();
		UUID tid = typeId;
		Instant now = clock.instant();
		tx.executeWithoutResult(s -> {
			jdbc.sql("""
					INSERT INTO partner_document (id, partner_id, document_type_id, title, status, request_note, requested_by, requested_at, created_at, updated_at)
					VALUES (:id, :p, :type, :title, 'REQUESTED', :note, :by, :now, :now, :now)""")
				.param("id", id).param("p", partnerId).param("type", tid).param("title", title).param("note", note).param("by", actor.id())
				.param("now", Timestamp.from(now)).update();
			Map<String, Object> meta = new LinkedHashMap<>();
			meta.put("documentId", id.toString());
			meta.put("documentTypeId", tid.toString());
			meta.put("note", note);
			registry.audit(actor, "partner.document_request", "partner", partnerId.toString(), meta);
		});
		return get(partnerId, id, true);
	}

	/** {status: APPROVED | REJECTED, note} for a document that has a file (a note is required to reject). */
	public Map<String, Object> review(UUID partnerId, UUID id, Map<String, Object> body, StaffActor actor) {
		Map<String, String> errors = new LinkedHashMap<>();
		app.adera.partner.common.Fields.onlyKnown(body, java.util.Set.of("status", "note"), errors);
		String status = body.get("status") == null ? "" : String.valueOf(body.get("status")).trim().toUpperCase(Locale.ROOT);
		if (!status.equals("APPROVED") && !status.equals("REJECTED")) {
			errors.put("status", "must be APPROVED or REJECTED");
		}
		String note = app.adera.partner.common.Fields.text(body, "note", 500, errors);
		if (status.equals("REJECTED") && note == null && !errors.containsKey("note")) {
			errors.put("note", "required when rejecting: what is wrong");
		}
		app.adera.partner.common.Fields.throwIfAny(errors);
		Map<String, Object> doc = get(partnerId, id, true);
		if (!Boolean.TRUE.equals(doc.get("hasFile"))) {
			throw ApiException.conflict("no_file_yet");
		}
		tx.executeWithoutResult(s -> {
			jdbc.sql("UPDATE partner_document SET status = :s, review_note = :n, reviewed_by = :by, reviewed_at = :now, updated_at = :now WHERE id = :id")
				.param("id", id).param("s", status).param("n", note).param("by", actor.id()).param("now", Timestamp.from(clock.instant())).update();
			Map<String, Object> meta = new LinkedHashMap<>();
			meta.put("documentId", id.toString());
			meta.put("status", status);
			meta.put("note", note);
			registry.audit(actor, "partner.document_review", "partner", partnerId.toString(), meta);
		});
		return get(partnerId, id, true);
	}

	/**
	 * The owner uploads from the portal: into a requested slot ({@code requestId}; also to replace a rejected file) or as a new document
	 * with a title. The document then waits for staff review (UPLOADED).
	 */
	public Map<String, Object> partnerUpload(Access access, MultipartFile file, String title, UUID requestId, String ip) {
		access.requireOwner();
		UUID partnerId = access.partner().id();
		StoredFile f = read(file);
		Instant now = clock.instant();
		if (requestId != null) {
			Map<String, Object> slot = get(partnerId, requestId, false);
			String st = String.valueOf(slot.get("status"));
			if (!st.equals("REQUESTED") && !st.equals("REJECTED")) {
				throw ApiException.conflict("not_waiting_for_a_file");
			}
			String previous = jdbc.sql("SELECT file_key FROM partner_document WHERE id = :id").param("id", requestId).query(String.class).optional().orElse(null);
			String key = DocumentStorage.key(partnerId, requestId, UUID.randomUUID(), f.extension());
			storage.put(key, f.bytes(), f.contentType());
			try {
				tx.executeWithoutResult(s -> {
					jdbc.sql("""
							UPDATE partner_document SET status = 'UPLOADED', file_key = :key, file_name = :name, content_type = :ct, size_bytes = :size,
							       uploaded_by_member = :m, uploaded_by_staff = NULL, uploaded_at = :now, review_note = NULL, reviewed_by = NULL, reviewed_at = NULL,
							       updated_at = :now WHERE id = :id""")
						.param("id", requestId).param("key", key).param("name", f.fileName()).param("ct", f.contentType()).param("size", (long) f.bytes().length)
						.param("m", access.member().id()).param("now", Timestamp.from(now)).update();
					memberAudit.record(access.member(), "document.upload", "document", requestId.toString(), meta(requestId, String.valueOf(slot.get("title")), f), ip);
				});
			}
			catch (RuntimeException e) {
				storage.delete(key);
				throw e;
			}
			if (previous != null) {
				storage.delete(previous);
			}
			return get(partnerId, requestId, false);
		}
		if (title == null || title.isBlank() || title.strip().length() > 200) {
			throw ApiException.validation("title", "required: what this document is (at most 200 characters), or send requestId");
		}
		UUID id = UUID.randomUUID();
		String key = DocumentStorage.key(partnerId, id, UUID.randomUUID(), f.extension());
		storage.put(key, f.bytes(), f.contentType());
		try {
			tx.executeWithoutResult(s -> {
				jdbc.sql("""
						INSERT INTO partner_document (id, partner_id, title, status, file_key, file_name, content_type, size_bytes, uploaded_by_member, uploaded_at,
						                              created_at, updated_at)
						VALUES (:id, :p, :title, 'UPLOADED', :key, :name, :ct, :size, :m, :now, :now, :now)""")
					.param("id", id).param("p", partnerId).param("title", title.strip()).param("key", key).param("name", f.fileName()).param("ct", f.contentType())
					.param("size", (long) f.bytes().length).param("m", access.member().id()).param("now", Timestamp.from(now)).update();
				memberAudit.record(access.member(), "document.upload", "document", id.toString(), meta(id, title.strip(), f), ip);
			});
		}
		catch (RuntimeException e) {
			storage.delete(key);
			throw e;
		}
		return get(partnerId, id, false);
	}

	/** A 5-minute link to the file: {url, fileName, expiresAt}. */
	public Map<String, Object> download(UUID partnerId, UUID id) {
		String name = jdbc.sql("SELECT file_name FROM partner_document WHERE partner_id = :p AND id = :id").param("p", partnerId).param("id", id)
			.query(String.class).optional().orElse(null);
		String url = downloadUrl(partnerId, id);
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("url", url);
		out.put("fileName", name);
		out.put("expiresAt", clock.instant().plus(Duration.ofMinutes(props.storage().presignMinutes())));
		return out;
	}

	/** A 5-minute link to the file. */
	public String downloadUrl(UUID partnerId, UUID id) {
		Map<String, Object> doc = jdbc.sql("SELECT file_key, file_name FROM partner_document WHERE partner_id = :p AND id = :id").param("p", partnerId)
			.param("id", id).query().listOfRows().stream().findFirst().orElseThrow(ApiException::notFound);
		if (doc.get("file_key") == null) {
			throw ApiException.conflict("no_file_yet");
		}
		return storage.presignedDownloadUrl((String) doc.get("file_key"), (String) doc.get("file_name"), Duration.ofMinutes(props.storage().presignMinutes()));
	}

	private String title(String title, UUID typeId) {
		if (title != null && !title.isBlank()) {
			if (title.strip().length() > 200) {
				throw ApiException.validation("title", "at most 200 characters");
			}
			if (typeId != null) {
				types.find(typeId).orElseThrow(() -> ApiException.validation("documentTypeId", "unknown document type"));
			}
			return title.strip();
		}
		if (typeId == null) {
			throw ApiException.validation("title", "required: what this document is (or give documentTypeId)");
		}
		Map<String, Object> type = types.find(typeId).orElseThrow(() -> ApiException.validation("documentTypeId", "unknown document type"));
		return String.valueOf(((Map<?, ?>) type.get("name")).get("en"));
	}

	/** PDF, PNG or JPEG by content; at most the configured size (10 MB). */
	StoredFile read(MultipartFile file) {
		if (file == null || file.isEmpty()) {
			throw ApiException.validation("file", "required: a PDF, PNG or JPEG file (multipart field 'file')");
		}
		if (file.getSize() > props.documentMaxBytes()) {
			throw new ApiException(413, "file_too_large");
		}
		byte[] bytes;
		try {
			bytes = file.getBytes();
		}
		catch (IOException e) {
			throw ApiException.validation("file", "could not read the upload");
		}
		String[] kind = sniff(bytes);
		if (kind == null) {
			throw ApiException.validation("file", "must be a PDF, PNG or JPEG file");
		}
		String original = file.getOriginalFilename() == null ? "" : file.getOriginalFilename().replaceAll("[\\\\/]", "_").strip();
		if (original.isEmpty()) {
			original = "document." + kind[1];
		}
		if (original.length() > 200) {
			original = original.substring(original.length() - 200);
		}
		return new StoredFile(bytes, kind[0], kind[1], original);
	}

	static String[] sniff(byte[] b) {
		if (b.length >= 5 && b[0] == '%' && b[1] == 'P' && b[2] == 'D' && b[3] == 'F' && b[4] == '-') {
			return new String[] { "application/pdf", "pdf" };
		}
		if (b.length >= 8 && (b[0] & 0xff) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G' && b[4] == 0x0d && b[5] == 0x0a && b[6] == 0x1a && b[7] == 0x0a) {
			return new String[] { "image/png", "png" };
		}
		if (b.length >= 3 && (b[0] & 0xff) == 0xff && (b[1] & 0xff) == 0xd8 && (b[2] & 0xff) == 0xff) {
			return new String[] { "image/jpeg", "jpg" };
		}
		return null;
	}

	private static Map<String, Object> meta(UUID id, String title, StoredFile f) {
		Map<String, Object> meta = new LinkedHashMap<>();
		meta.put("documentId", id.toString());
		meta.put("title", title);
		meta.put("fileName", f.fileName());
		meta.put("contentType", f.contentType());
		meta.put("sizeBytes", f.bytes().length);
		return meta;
	}

}
