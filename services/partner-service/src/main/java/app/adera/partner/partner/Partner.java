package app.adera.partner.partner;

import java.time.Instant;
import java.util.UUID;

/** A partner company. */
public record Partner(UUID id, String status, String statusReason, String kycStatus, String kycNote, UUID kycDecidedBy, Instant kycDecidedAt,
		Company company, UUID createdBy, Instant createdAt, Instant updatedAt) {

	public boolean active() {
		return "ACTIVE".equals(status);
	}

	/** The company and simple KYC data (what staff type in; documents are separate). */
	public record Company(String legalName, String tradeName, String country, String registrationNumber, String taxId, String address,
			String website, String email, String phone) {
	}

}
