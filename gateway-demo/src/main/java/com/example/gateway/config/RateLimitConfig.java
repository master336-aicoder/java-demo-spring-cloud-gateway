package com.example.gateway.config;

import org.springframework.cloud.gateway.filter.ratelimit.KeyResolver;
import org.springframework.cloud.gateway.route.RouteDefinitionLocator;
import org.springframework.cloud.gateway.support.ConfigurationService;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import reactor.core.publisher.Mono;

import java.net.InetSocketAddress;
import java.util.Optional;

/**
 * 限流（RequestRateLimiter）相关的 KeyResolver 配置。
 *
 * <p>限流的本质是：为每个"限流键"维护一个令牌桶。
 * {@code KeyResolver} 决定"用什么东西作为限流键"，例如：</p>
 * <ul>
 *   <li>按用户：{@code X-User-Id} 请求头；</li>
 *   <li>按 IP：客户端地址；</li>
 *   <li>按接口：请求路径。</li>
 * </ul>
 *
 * <p>限流本身由 {@code RequestRateLimiter} 过滤器完成，
 * 但必须提供一个名为 {@code keyResolver} 的 {@link KeyResolver} Bean，
 * 否则过滤器会在启动时报 "No KeyResolver bean found"。</p>
 */
@Configuration
public class RateLimitConfig {

    /**
     * 内存令牌桶限流器。
     *
     * <p><b>必须提供</b>：Spring Cloud Gateway 4.1.9 的
     * {@code requestRateLimiterGatewayFilterFactory} bean 需要同时注入
     * {@code RateLimiter} 与 {@code KeyResolver} 两个 bean，
     * 缺少任何一个过滤器都不会被注册，启动即报
     * {@code Unable to find GatewayFilterFactory with name RequestRateLimiter}。</p>
     */
    @Bean
    public InMemoryRateLimiter rateLimiter(ConfigurationService configurationService,
                                           RouteDefinitionLocator routeDefinitionLocator) {
        return new InMemoryRateLimiter(configurationService, routeDefinitionLocator);
    }

    /**
     * 按用户维度限流：优先取 X-User-Id 头，缺失时退化为按客户端 IP。
     *
     * <p>{@code @Primary}：当存在多个 KeyResolver Bean 时，
     * 指定默认使用哪一个；也可以在路由上用
     * {@code filters: - RequestRateLimiter=10,10,key-resolver:@userKeyResolver} 显式指定。</p>
     */
    @Bean
    @Primary
    public KeyResolver userKeyResolver() {
        return exchange -> {
            String userId = exchange.getRequest().getHeaders().getFirst("X-User-Id");
            if (userId != null && !userId.isBlank()) {
                return Mono.just("user:" + userId);
            }
            return Mono.just("ip:" + resolveIp(exchange));
        };
    }

    /**
     * 按路径维度限流：同一路径的所有请求共享一个令牌桶。
     */
    @Bean
    public KeyResolver pathKeyResolver() {
        return exchange -> Mono.just(
                "path:" + exchange.getRequest().getURI().getRawPath());
    }

    private String resolveIp(org.springframework.web.server.ServerWebExchange exchange) {
        // 优先使用真实客户端 IP（需上游 Nginx 正确透传 X-Forwarded-For）
        String forwardedFor = exchange.getRequest().getHeaders().getFirst("X-Forwarded-For");
        if (forwardedFor != null && !forwardedFor.isBlank()) {
            return forwardedFor.split(",")[0].trim();
        }
        InetSocketAddress address = exchange.getRequest().getRemoteAddress();
        return Optional.ofNullable(address)
                .map(InetSocketAddress::getAddress)
                .map(java.net.InetAddress::getHostAddress)
                .orElse("unknown");
    }
}
