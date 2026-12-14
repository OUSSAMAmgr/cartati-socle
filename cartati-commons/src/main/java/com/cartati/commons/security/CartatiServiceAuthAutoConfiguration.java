package com.cartati.commons.security;

import java.time.Clock;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.web.client.RestClientAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.web.client.RestClient;

/**
 * Jeton de service pour les appels sortants, actif dès que {@code cartati.service-auth.client-id} est renseigné.
 * Le service injecte ensuite {@link ServiceTokenInterceptor} dans ses RestClient.
 */
@AutoConfiguration(after = RestClientAutoConfiguration.class)
@ConditionalOnExpression("!'${cartati.service-auth.client-id:}'.isBlank()")
@EnableConfigurationProperties(ServiceAuthProperties.class)
public class CartatiServiceAuthAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public ServiceTokenProvider serviceTokenProvider(ServiceAuthProperties properties,
                                                     ObjectProvider<RestClient.Builder> builder) {
        return new ServiceTokenProvider(properties, builder.getIfAvailable(RestClient::builder), Clock.systemUTC());
    }

    @Bean
    @ConditionalOnMissingBean
    public ServiceTokenInterceptor serviceTokenInterceptor(ServiceTokenProvider serviceTokenProvider) {
        return new ServiceTokenInterceptor(serviceTokenProvider);
    }
}
