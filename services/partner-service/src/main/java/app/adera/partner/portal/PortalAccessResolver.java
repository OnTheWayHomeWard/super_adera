package app.adera.partner.portal;

import java.util.List;
import java.util.UUID;

import app.adera.partner.auth.TrustFilter;
import app.adera.partner.common.ApiException;
import app.adera.partner.member.Access;
import app.adera.partner.member.AccessService;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.MethodParameter;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** Gives portal handlers an {@link Access} built from the gateway-verified X-Partner-User-Id / X-Partner-Id (checked again here). */
@Configuration(proxyBeanMethods = false)
public class PortalAccessResolver implements HandlerMethodArgumentResolver, WebMvcConfigurer {

	private final AccessService access;

	public PortalAccessResolver(AccessService access) {
		this.access = access;
	}

	@Override
	public void addArgumentResolvers(List<HandlerMethodArgumentResolver> resolvers) {
		resolvers.add(this);
	}

	@Override
	public boolean supportsParameter(MethodParameter parameter) {
		return parameter.getParameterType() == Access.class;
	}

	@Override
	public Object resolveArgument(MethodParameter parameter, ModelAndViewContainer mav, NativeWebRequest request, WebDataBinderFactory binders) {
		try {
			return access.of(UUID.fromString(String.valueOf(request.getHeader(TrustFilter.PARTNER_USER))),
					UUID.fromString(String.valueOf(request.getHeader(TrustFilter.PARTNER))));
		}
		catch (IllegalArgumentException e) {
			throw new ApiException(401, "not_signed_in");
		}
	}

}
