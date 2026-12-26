package com.krikbuzz.live.redis;

import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.ObjectMapper;

/**
 * Registers the Redis pub/sub relay ONLY when REDIS_URL (app.redis.url) is non-blank.
 * Without REDIS_URL, {@link NoOpWsEventRelay} is registered and single-instance behavior is unchanged.
 */
@Configuration
public class RedisRelayConfig {

    @Bean
    @ConditionalOnExpression("T(org.springframework.util.StringUtils).hasText('${app.redis.url:}')")
    public WsEventRelay redisWsEventRelay(AppRedisProperties properties, ObjectMapper objectMapper) {
        return new RedisWsEventRelay(properties, objectMapper);
    }

    @Bean
    @ConditionalOnExpression("!T(org.springframework.util.StringUtils).hasText('${app.redis.url:}')")
    public WsEventRelay noOpWsEventRelay() {
        return new NoOpWsEventRelay();
    }
}
