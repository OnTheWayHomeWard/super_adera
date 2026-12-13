package app.adera.partner.document;

import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import app.adera.partner.auth.StaffActor;
import app.adera.partner.auth.StaffRole;
import app.adera.partner.common.ApiException;
import app.adera.partner.common.ClientIp;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/** Backoffice: a partner's KYC documents and the list of document types. Any staff role reads and downloads; ADMIN and above change. */
@RestController
public class DocumentAdminController {

	private final DocumentService documents;
	private final DocumentTypeService types;

	public DocumentAdminController(DocumentService documents, DocumentTypeService types) {
		this.documents = documents;
		this.types = types;
	}

	private static StaffActor writer(UUID id, StaffRole role, HttpServletRequest request) {
		role.require(StaffRole.ADMIN);
		return new StaffActor(id, role, ClientIp.of(request));
	}

	@GetMapping("/admin/api/v1/partners/{id}/documents")
	public List<Map<String, Object>> list(@PathVariable UUID id) {
		return documents.list(id, true);
	}

	@PostMapping("/admin/api/v1/partners/{id}/documents")
	public ResponseEntity<Map<String, Object>> upload(@RequestHeader("X-Staff-Id") UUID staffId, @RequestHeader("X-Staff-Role") StaffRole role,
			@PathVariable UUID id, @RequestPart(name = "file", required = false) MultipartFile file, @RequestParam(required = false) String title,
			@RequestParam(required = false) String documentTypeId, HttpServletRequest request) {
		StaffActor actor = writer(staffId, role, request);
		return ResponseEntity.status(HttpStatus.CREATED).body(documents.staffUpload(id, file, title, uuidOrNull(documentTypeId, "documentTypeId"), actor));
	}

	@PostMapping("/admin/api/v1/partners/{id}/documents/requests")
	public ResponseEntity<Map<String, Object>> request(@RequestHeader("X-Staff-Id") UUID staffId, @RequestHeader("X-Staff-Role") StaffRole role,
			@PathVariable UUID id, @RequestBody Map<String, Object> body, HttpServletRequest request) {
		return ResponseEntity.status(HttpStatus.CREATED).body(documents.request(id, body, writer(staffId, role, request)));
	}

	@PostMapping("/admin/api/v1/partners/{id}/documents/{docId}/review")
	public Map<String, Object> review(@RequestHeader("X-Staff-Id") UUID staffId, @RequestHeader("X-Staff-Role") StaffRole role, @PathVariable UUID id,
			@PathVariable UUID docId, @RequestBody Map<String, Object> body, HttpServletRequest request) {
		return documents.review(id, docId, body, writer(staffId, role, request));
	}

	/** 302 to a 5-minute presigned link; with {@code Accept: application/json} 200 {url, fileName, expiresAt} instead (a fetch with a token
	 * cannot read a cross-origin redirect). */
	@GetMapping("/admin/api/v1/partners/{id}/documents/{docId}/download")
	public ResponseEntity<?> download(@PathVariable UUID id, @PathVariable UUID docId,
			@RequestHeader(value = "Accept", required = false) String accept) {
		return linkOrRedirect(documents.download(id, docId), accept);
	}

	public static ResponseEntity<?> linkOrRedirect(Map<String, Object> link, String accept) {
		if (accept != null && accept.contains("application/json")) {
			return ResponseEntity.ok().header("Cache-Control", "no-store").body(link);
		}
		return ResponseEntity.status(HttpStatus.FOUND).location(URI.create(String.valueOf(link.get("url")))).header("Cache-Control", "no-store").build();
	}

	@GetMapping("/admin/api/v1/document-types")
	public List<Map<String, Object>> types() {
		return types.list();
	}

	@PostMapping("/admin/api/v1/document-types")
	public ResponseEntity<Map<String, Object>> createType(@RequestHeader("X-Staff-Id") UUID staffId, @RequestHeader("X-Staff-Role") StaffRole role,
			@RequestBody Map<String, Object> body, HttpServletRequest request) {
		return ResponseEntity.status(HttpStatus.CREATED).body(types.create(body, writer(staffId, role, request)));
	}

	@PatchMapping("/admin/api/v1/document-types/{typeId}")
	public Map<String, Object> updateType(@RequestHeader("X-Staff-Id") UUID staffId, @RequestHeader("X-Staff-Role") StaffRole role,
			@PathVariable UUID typeId, @RequestBody Map<String, Object> body, HttpServletRequest request) {
		return types.update(typeId, body, writer(staffId, role, request));
	}

	static UUID uuidOrNull(String raw, String field) {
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
