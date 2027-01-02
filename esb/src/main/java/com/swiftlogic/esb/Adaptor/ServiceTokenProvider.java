package com.swiftlogic.esb.Adaptor;

import com.swiftlogic.esb.Exceptions.ServiceOutageException;
import lombok.RequiredArgsConstructor;
import org.springframework.security.oauth2.client.OAuth2AuthorizeRequest;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.core.OAuth2AuthorizationException;
import org.springframework.stereotype.Component;

/** Provides the token that proves to other systems that a request comes from the ESB. */
@Component
@RequiredArgsConstructor
public class ServiceTokenProvider {

    private static final String ESB = "esb";

    private final OAuth2AuthorizedClientManager serviceClientManager;
    private final OAuth2AuthorizedClientService clients;

    /** Returns the current token, or gets a new one if it is about to expire. */
    public String getToken() {
        try {
            OAuth2AuthorizedClient client = serviceClientManager.authorize(
                    OAuth2AuthorizeRequest.withClientRegistrationId(ESB).principal(ESB).build());
            if (client == null) {
                throw new IllegalStateException("The esb client is not configured for client credentials");
            }
            return client.getAccessToken().getTokenValue();
        } catch (OAuth2AuthorizationException e) {
            // Never the order's fault, even if Keycloak refuses the ESB's secret
            throw new ServiceOutageException("KEYCLOAK", "The ESB can't log in to Keycloak: " + e.getMessage(), e);
        }
    }

    /** Drops the token, so the next call gets a new one. Use it when a system may have refused the token. */
    public void forgetToken() {
        clients.removeAuthorizedClient(ESB, ESB);
    }
}
