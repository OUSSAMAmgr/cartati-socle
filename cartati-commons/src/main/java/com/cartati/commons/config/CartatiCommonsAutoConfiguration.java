package com.cartati.commons.config;

import com.cartati.commons.web.TransactionIdFilter;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.autoconfigure.jackson.Jackson2ObjectMapperBuilderCustomizer;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;

import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Activée automatiquement dès qu'un service dépend de cartati-commons
 * (META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports).
 */
@AutoConfiguration(before = JacksonAutoConfiguration.class)
public class CartatiCommonsAutoConfiguration {

    @Bean
    @ConditionalOnClass(ObjectMapper.class)
    public Jackson2ObjectMapperBuilderCustomizer cartatiJacksonCustomizer() {
        return CartatiJackson::configure;
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    static class ServletConfiguration {

        /**
         * Juste après le filtre de corrélation éventuel et le filtre d'observation HTTP de Spring Boot
         * ({@code HIGHEST_PRECEDENCE + 1}, qui ouvre le span serveur : on peut ainsi le taguer), avant tout le
         * reste (sécurité comprise).
         */
        @Bean
        public FilterRegistrationBean<TransactionIdFilter> transactionIdFilter() {
            FilterRegistrationBean<TransactionIdFilter> registration =
                    new FilterRegistrationBean<>(new TransactionIdFilter());
            registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 2);
            return registration;
        }
    }
}
