package com.example.gateway.handler;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;

/**
 * 熔断降级处理器（Fallback）。
 *
 * <p>Spring Cloud Gateway 的 {@code CircuitBreaker} 过滤器在下游不可用时，
 * 会把请求<b>转发</b>（forward，不是重定向）到配置的 {@code fallbackUri}，
 * 由本类接管并返回降级响应。</p>
 *
 * <p>关键机制：{@code ForwardRoutingFilter}（order = HIGHEST_PRECEDENCE）
 * 会在所有 GlobalFilter 之前执行，把 fallbackUri 解析为本地路由，
 * 从而避免降级请求再次进入转发链路造成死循环。</p>
 */
@RestController
public class FallbackController {

    private static final Logger log = LoggerFactory.getLogger(FallbackController.class);

    /**
     * 熔断降级入口。
     *
     * <p>返回 {@code Mono<Void>} 并直接操作 response，
     * 这样可以完全控制降级响应的状态码与响应体结构。</p>
     */
    @RequestMapping("/fallback")
    public Mono<Void> fallback(ServerWebExchange exchange) {
        String originalPath = exchange.getRequest().getURI().getRawPath();
        log.warn("触发熔断降级: path={}, remote={}", originalPath,
                exchange.getRequest().getRemoteAddress());

        exchange.getResponse().setStatusCode(HttpStatus.SERVICE_UNAVAILABLE);
        exchange.getResponse().getHeaders().setContentType(MediaType.APPLICATION_JSON);

        String json = "{\"code\":503,\"error\":\"Service Unavailable\","
                + "\"message\":\"下游服务暂时不可用，已触发熔断降级\","
                + "\"path\":\"" + originalPath + "\"}";

        return exchange.getResponse().writeWith(
                Mono.fromSupplier(() -> exchange.getResponse().bufferFactory()
                        .wrap(json.getBytes(StandardCharsets.UTF_8))));
    }
}
