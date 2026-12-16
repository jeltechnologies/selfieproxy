package online.selfieproxy.portal.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The default session limits for every server protected with Selfie Proxy login, from the same
 * SSO_SESSION_IDLE_MINUTES/SSO_SESSION_MAX_MINUTES that boringproxy enforces. Only shown and
 * validated against here (see ServerController) -- a Server without its own limits stores nothing,
 * and boringproxy applies the default itself.
 */
@ConfigurationProperties(prefix = "sso")
public record SsoSessionProperties(int sessionIdleMinutes, int sessionMaxMinutes) {
}
