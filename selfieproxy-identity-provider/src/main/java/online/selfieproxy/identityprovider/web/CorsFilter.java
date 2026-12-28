package online.selfieproxy.identityprovider.web;

import java.io.IOException;
import java.util.Set;

import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import online.selfieproxy.identityprovider.domain.ProgramStore;

/**
 * Lets an OIDC client that runs in the browser get its tokens from its own web pages. What is public anyway may be read from
 * anywhere, the rest only from where such a program's redirect addresses are. Cookies are never allowed along.
 */
@Component
public class CorsFilter extends OncePerRequestFilter {

	private static final Set<String> PUBLIC = Set.of("/.well-known/openid-configuration", "/jwks.json", KeycloakPaths.CERTS);
	private static final Set<String> PROGRAMS_ONLY = Set.of("/token", "/userinfo",
			KeycloakPaths.TOKEN, KeycloakPaths.USERINFO);

	private final ProgramStore programStore;

	public CorsFilter(ProgramStore programStore) {
		this.programStore = programStore;
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		String origin = request.getHeader(HttpHeaders.ORIGIN);
		String path = request.getRequestURI();
		boolean open = PUBLIC.contains(path);
		if (origin == null || !(open || PROGRAMS_ONLY.contains(path))) {
			chain.doFilter(request, response);
			return;
		}
		if (!open) {
			response.addHeader(HttpHeaders.VARY, HttpHeaders.ORIGIN);
		}
		boolean allowed = open || programStore.list().stream().anyMatch(program -> program.allowsOrigin(origin));
		if (allowed) {
			response.setHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, open ? "*" : origin);
		}
		if (request.getMethod().equals("OPTIONS") && request.getHeader(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD) != null) {
			if (allowed) {
				response.setHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_METHODS, "GET, POST");
				response.setHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_HEADERS, "Authorization, Content-Type");
				response.setHeader(HttpHeaders.ACCESS_CONTROL_MAX_AGE, "600");
			}
			response.setStatus(HttpServletResponse.SC_NO_CONTENT);
			return;
		}
		chain.doFilter(request, response);
	}
}
