package com.wayn.data.redis.config;

import org.apache.commons.lang3.StringUtils;
import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.config.Config;
import org.redisson.config.SingleServerConfig;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.data.redis.RedisProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

/**
 * Redisson 客户端配置。
 * 显式引入 Redisson 核心库而非 redisson-spring-boot-starter，避免覆盖底座原有的
 * LettuceConnectionFactory 与 GenericFastJsonRedisSerializer 配置，同时平滑获得
 * Redisson 可重入锁（WatchDog 自动续期）与 RBloomFilter 能力。
 */
@Configuration
public class RedissonConfig {

    private static final long DEFAULT_WATCHDOG_TIMEOUT_MS = 30_000L;
    private static final int DEFAULT_TIMEOUT_MS = 3_000;

    @Bean(destroyMethod = "shutdown")
    @ConditionalOnMissingBean(RedissonClient.class)
    public RedissonClient redissonClient(RedisProperties redisProperties) {
        Config config = new Config();
        config.setLockWatchdogTimeout(DEFAULT_WATCHDOG_TIMEOUT_MS);

        boolean sslEnabled = redisProperties.getSsl() != null && redisProperties.getSsl().isEnabled();
        String scheme = sslEnabled ? "rediss://" : "redis://";
        String host = StringUtils.defaultIfBlank(redisProperties.getHost(), "127.0.0.1");
        int port = redisProperties.getPort() > 0 ? redisProperties.getPort() : 6379;

        SingleServerConfig serverConfig = config.useSingleServer()
                .setAddress(scheme + host + ":" + port)
                .setDatabase(redisProperties.getDatabase())
                .setConnectionMinimumIdleSize(4)
                .setConnectionPoolSize(16);

        if (StringUtils.isNotBlank(redisProperties.getUsername())) {
            serverConfig.setUsername(redisProperties.getUsername());
        }
        if (StringUtils.isNotBlank(redisProperties.getPassword())) {
            serverConfig.setPassword(redisProperties.getPassword());
        }
        Duration timeout = redisProperties.getTimeout();
        if (timeout != null && !timeout.isZero() && !timeout.isNegative()) {
            serverConfig.setTimeout((int) Math.min(Integer.MAX_VALUE, timeout.toMillis()));
        } else {
            serverConfig.setTimeout(DEFAULT_TIMEOUT_MS);
        }
        return Redisson.create(config);
    }
}
