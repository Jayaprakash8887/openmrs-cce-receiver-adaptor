package org.openphc.cce.receiver.config;

import org.openphc.cce.receiver.exception.OAuth2TokenException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.time.Instant;

@Component
public class OAuth2TokenProvider {

    private static final Logger log = LoggerFactory.getLogger(OAuth2TokenProvider.class);

    private final OpenMrsProperties properties;
    private volatile String cachedToken;
    private volatile Instant tokenExpiry = Instant.MIN;

    public OAuth2TokenProvider(OpenMrsProperties properties) {
        this.properties = properties;
    }

    public synchronized String getAccessToken() {
        if (cachedToken != null && Instant.now().isBefore(tokenExpiry)) {
            return cachedToken;
        }

        var auth = properties.auth();
        if (auth == null || auth.oauth2() == null || auth.oauth2().tokenUrl() == null) {
            throw new IllegalStateException("OAuth2 configuration not provided");
        }

        var oauth2 = auth.oauth2();
        String body = "grant_type=client_credentials"
                + "&client_id=" + oauth2.clientId()
                + "&client_secret=" + oauth2.clientSecret();
        if (oauth2.scope() != null && !oauth2.scope().isBlank()) {
            body += "&scope=" + oauth2.scope();
        }

        log.debug("Requesting OAuth2 token from {}", oauth2.tokenUrl());

        // Every failure here is an OAuth2TokenException: the token server is down, refused us, or
        // sent an answer without a token. Callers treat it as "OpenMRS could not answer" (503).
        OAuth2TokenResponse token = OAuth2TokenResponse.read(requestToken(oauth2.tokenUrl(), body));
        cachedToken = token.accessToken();
        tokenExpiry = Instant.now().plusSeconds(token.lifetimeSeconds() - 30); // refresh 30s before expiry

        log.debug("OAuth2 token acquired, expires in {}s", token.lifetimeSeconds());
        return cachedToken;
    }

    /**
     * Asks the token server for a token. A 4xx from the token server (for example 400
     * {@code invalid_client}) is wrapped, so it is never mistaken for OpenMRS refusing a resource.
     */
    private static String requestToken(String tokenUrl, String form) {
        try {
            return RestClient.create()
                    .post()
                    .uri(tokenUrl)
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .body(form)
                    .retrieve()
                    .body(String.class);
        } catch (RestClientException e) {
            throw new OAuth2TokenException("OAuth2 token request to " + tokenUrl + " failed: " + e.getMessage(), e);
        }
    }

    /**
     * Forgets a token OpenMRS refused (401), so the next call fetches a new one. Without this, every
     * retry would send the same refused token until it expires by the clock.
     *
     * <p>Only that exact token is dropped. If another thread already fetched a new one, it stays.
     */
    public synchronized void invalidate(String refusedToken) {
        if (refusedToken != null && refusedToken.equals(cachedToken)) {
            log.info("OpenMRS refused the cached OAuth2 token; a new one will be fetched");
            cachedToken = null;
            tokenExpiry = Instant.MIN;
        }
    }
}
