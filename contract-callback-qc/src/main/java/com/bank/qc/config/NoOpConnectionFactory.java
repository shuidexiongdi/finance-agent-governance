package com.bank.qc.config;

import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;

/**
 * demo 模式占位连接工厂：满足 RedisTemplate 初始化校验，实际所有数据操作
 * 由 InMemoryStringRedisTemplate 覆盖，不会触发真实连接。
 */
public class NoOpConnectionFactory extends LettuceConnectionFactory {

    public NoOpConnectionFactory() {
        super(new RedisStandaloneConfiguration("127.0.0.1", 6379));
    }

    @Override
    public void afterPropertiesSet() {
        // 不初始化 Lettuce 连接池，避免连接真实 Redis
    }

    @Override
    public RedisConnection getConnection() {
        throw new UnsupportedOperationException("demo 模式禁止真实 Redis 连接");
    }
}
