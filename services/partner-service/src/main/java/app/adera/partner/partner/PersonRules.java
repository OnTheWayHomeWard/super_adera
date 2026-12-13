package app.adera.partner.partner;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import app.adera.partner.common.ApiException;
import app.adera.partner.common.Fields;

/** A person to invite (the owner, or a team member): name, email, phone?, title?. */
public record PersonRules(String name, String email, String phone, String title) {

	public static PersonRules parse(Map<String, Object> body, Set<String> extraAllowed) {
		Map<String, String> errors = new LinkedHashMap<>();
		java.util.Set<String> allowed = new java.util.HashSet<>(Set.of("name", "email", "phone", "title"));
		allowed.addAll(extraAllowed);
		Fields.onlyKnown(body, allowed, errors);
		String name = Fields.required(body, "name", 150, errors);
		String email = Fields.email(body, "email", true, errors);
		String phone = Fields.phone(body, "phone", errors);
		String title = Fields.text(body, "title", 100, errors);
		if (!errors.isEmpty()) {
			throw ApiException.validation(errors);
		}
		return new PersonRules(name, email, phone, title);
	}

}
