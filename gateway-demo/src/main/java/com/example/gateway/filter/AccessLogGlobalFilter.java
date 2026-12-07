package com.example.gateway.filter;

import com.example.gateway.config.GatewayDemoProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.core.Ordered;
import org.springframework.http.HttpStatusCode;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 全局访问日志过滤器（GlobalFilter）。
 *
 * <p>本类演示网关过滤器的<b>前置 / 后置双阶段</b>机制，这是 Spring Cloud Gateway
 * 区别于普通拦截器最容易被忽视的地方：</p>
 * <ol>
 *   <li><b>前置阶段</b>：{@code chain.filter(exchange)} 之前的代码，按 order 升序执行；</li>
 *   <li><b>后置阶段</b>：{@code chain.filter(exchange)} 返回的 Mono 被订阅后，
 *       注册的 {@code doFinally/doOnSuccess/doOnError} 回调按 order <b>逆序</b>执行。</li>
 * </ol>
 *
 * <p>因此一个 order 为 10 的过滤器，如果前置阶段排在 order 为 5 的过滤器之后，
 * 它的后置阶段反而会<b>先</b>执行——这与 Servlet Filter 链的直觉完全相反。</p>
 *
 * <p>耗时统计要放在后置阶段，因为只有在请求真正完成后，
 * {@code GATEWAY_REQUEST_URL_ATTR} 与 {@code GATEWAY_RESPONSE_STATUS_CODE_ATTR}
 * 这两个 attribute 才已经被上游过滤器写入。</p>
 */
@Component
public class AccessLogGlobalFilter implements GlobalFilter, Ordered {

    private static final Logger log = LoggerFactory.getLogger(AccessLogGlobalFilter.class);

    private static final String START_TIME_ATTR = "gateway.demo.start.time";

    private final GatewayDemoProperties properties;

    private final AtomicLong counter = new AtomicLong();

    public AccessLogGlobalFilter(GatewayDemoProperties properties) {
        this.properties = properties;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        long startNanos = System.nanoTime();
        exchange.getAttributes().put(START_TIME_ATTR, startNanos);
        long seq = counter.incrementAndGet();

        // 前置阶段：请求还没发往下游
        String path = exchange.getRequest().getURI().getRawPath();
        log.info("[REQ #{}] {} {} from={}", seq, exchange.getRequest().getMethod(), path,
                exchange.getRequest().getRemoteAddress());

        // 关键：在响应提交前写入耗时响应头
        if (properties.isExposeLatencyHeader()) {
            exchange.getResponse().beforeCommit(() -> {
                long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L;
                exchange.getResponse().getHeaders().set("X-Response-Time-Ms", String.valueOf(elapsedMs));
                return Mono.empty();
            });
        }

        // 后置阶段：请求已完成（无论成功失败都会触发 doFinally）
        return chain.filter(exchange).doFinally(signal -> {
            long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L;
            // 注意：Spring Cloud Gateway 4.x 没有提供响应状态码的 exchange attribute 常量，
            // 正确的读取方式是 ServerHttpResponse#getStatusCode()，
            // 它返回 HttpStatusCode（Spring 6 起的新抽象），不是 HttpStatus 枚举
            HttpStatusCode status = exchange.getResponse().getStatusCode();
            Object upstreamUrl = exchange.getAttribute(
                    ServerWebExchangeUtils.GATEWAY_REQUEST_URL_ATTR);
            Route route = exchange.getAttribute(
                    ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR);

            log.info("[RES #{}] status={} cost={}ms route={} upstream={} signal={}",
                    seq,
                    status == null ? "N/A" : status.value(),
                    elapsedMs,
                    route == null ? "N/A" : route.getId(),
                    upstreamUrl == null ? "N/A" : upstreamUrl,
                    signal);
        });
    }

    /**
     * 访问日志的 order 要足够小，才能覆盖到尽可能长的处理链路。
     */
    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 50;
    }
}
