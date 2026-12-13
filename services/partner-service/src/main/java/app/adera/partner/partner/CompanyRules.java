package app.adera.partner.partner;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import app.adera.partner.common.ApiException;
import app.adera.partner.common.Fields;

/** The company fields, for create (legalName and country required) and for a partial update (absent = unchanged, null = cleared). */
public final class CompanyRules {

	static final Set<String> FIELDS = Set.of("legalName", "tradeName", "country", "registrationNumber", "taxId", "address", "website", "email", "phone");
	/** What the owner may change from the portal: contact details only (names and numbers are checked by Adera). */
	public static final Set<String> OWNER_FIELDS = Set.of("email", "phone", "address", "website");

	private CompanyRules() {
	}

	public static Partner.Company merge(Partner.Company current, Map<String, Object> body, Set<String> allowed) {
		Map<String, String> errors = new LinkedHashMap<>();
		Fields.onlyKnown(body, allowed, errors);
		Partner.Company base = current == null ? new Partner.Company(null, null, null, null, null, null, null, null, null) : current;
		String legal = body.containsKey("legalName") ? Fields.required(body, "legalName", 200, errors) : base.legalName();
		String trade = body.containsKey("tradeName") ? Fields.text(body, "tradeName", 200, errors) : base.tradeName();
		String country = base.country();
		if (body.containsKey("country")) {
			String c = Fields.required(body, "country", 2, errors);
			if (c != null && !Fields.COUNTRY.matcher(c.toUpperCase(Locale.ROOT)).matches()) {
				errors.put("country", "must be a two-letter country code like ET or US");
			}
			country = c == null ? null : c.toUpperCase(Locale.ROOT);
		}
		String reg = body.containsKey("registrationNumber") ? Fields.text(body, "registrationNumber", 100, errors) : base.registrationNumber();
		String tax = body.containsKey("taxId") ? Fields.text(body, "taxId", 100, errors) : base.taxId();
		String address = body.containsKey("address") ? Fields.text(body, "address", 500, errors) : base.address();
		String website = body.containsKey("website") ? Fields.website(body, "website", errors) : base.website();
		String email = body.containsKey("email") ? Fields.email(body, "email", false, errors) : base.email();
		String phone = body.containsKey("phone") ? Fields.phone(body, "phone", errors) : base.phone();
		if (current == null) {
			if (legal == null && !errors.containsKey("legalName")) {
				errors.put("legalName", "required");
			}
			if (country == null && !errors.containsKey("country")) {
				errors.put("country", "required: a two-letter country code like ET");
			}
		}
		if (!errors.isEmpty()) {
			throw ApiException.validation(errors);
		}
		return new Partner.Company(legal, trade, country, reg, tax, address, website, email, phone);
	}

}
