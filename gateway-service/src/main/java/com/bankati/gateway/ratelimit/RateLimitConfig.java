package com.bankati.gateway.ratelimit;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.cloud.gateway.filter.ratelimit.RedisRateLimiter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

/**
 * Deux seaux à jetons Redis (script Lua atomique de Spring Cloud Gateway) : l'état est dans Redis, donc partagé
 * par toutes les répliques de la gateway. Une limite en mémoire serait multipliée par le nombre de répliques.
 */
@Configuration
@EnableConfigurationProperties(RateLimitProperties.class)
public class RateLimitConfig {

    @Bean
    @Primary
    RedisRateLimiter apiRateLimiter(RateLimitProperties properties) {
        return limiter(properties.api());
    }

    @Bean
    RedisRateLimiter authRateLimiter(RateLimitProperties properties) {
        return limiter(properties.auth());
    }

    private static RedisRateLimiter limiter(RateLimitProperties.Limit limit) {
        return new RedisRateLimiter(limit.replenishRate(), limit.burstCapacity(), limit.requestedTokens());
    }
}
