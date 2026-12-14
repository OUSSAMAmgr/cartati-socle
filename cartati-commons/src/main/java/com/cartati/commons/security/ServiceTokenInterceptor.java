package com.cartati.commons.security;

import java.io.IOException;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpRequest;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;

/**
 * À poser sur les RestClient vers un autre service :
 * <pre>
 * RestClient.builder().requestInterceptor(serviceTokenInterceptor)
 *         .requestInterceptor(new TransactionIdPropagationInterceptor()) ...
 * </pre>
 * Ajoute {@code Authorization: Bearer <jeton de service>} (sauf si la requête en porte déjà un).
 */
public class ServiceTokenInterceptor implements ClientHttpRequestInterceptor {

    private final ServiceTokenProvider tokenProvider;

    public ServiceTokenInterceptor(ServiceTokenProvider tokenProvider) {
        this.tokenProvider = tokenProvider;
    }

    @Override
    public ClientHttpResponse intercept(HttpRequest request, byte[] body, ClientHttpRequestExecution execution)
            throws IOException {
        if (!request.getHeaders().containsKey(HttpHeaders.AUTHORIZATION)) {
            request.getHeaders().setBearerAuth(tokenProvider.token());
        }
        ClientHttpResponse response = execution.execute(request, body);
        if (response.getStatusCode().value() == 401) {
            // Jeton refusé (clé changée, horloge) : le prochain appel en redemandera un
            tokenProvider.invalidate();
        }
        return response;
    }
}
