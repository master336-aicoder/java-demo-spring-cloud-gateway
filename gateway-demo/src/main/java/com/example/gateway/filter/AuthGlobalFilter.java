package com.example.gateway.filter;

import com.example.gateway.config.GatewayDemoProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * 全局鉴权过滤器（GlobalFilter）。
 *
 * <p><b>为什么用 GlobalFilter 而不是普通 Filter：</b>Servlet 的
 * {@code javax/jakarta.servlet.Filter} 在 WebFlux（Reactor Netty）下完全不生效。
 * Spring Cloud Gateway 提供两套扩展点：</p>
 * <ul>
 *   <li>{@link GlobalFilter}：对所有路由生效，由 Spring 容器管理，可注入依赖，
 *       实现 {@code Ordered} 控制顺序；</li>
 *   <li>{@link org.springframework.web.server.WebFilter}：WebFlux 层的过滤器，
 *       在 Gateway 自己的过滤器链之前执行，适合做跨网关的通用 Web 层逻辑。</li>
 * </ul>
 *
 * <p><b>顺序语义：</b>GlobalFilter 的 {@code order} 数值越小越先执行，
 * 且"先执行"指的是<b>前置（pre）阶段</b>；filter 返回后是<b>后置（post）阶段</b>，
 *后置阶段按 order 逆序执行。这是理解网关过滤器链的关键。</p>
 *
 * <p>这里取 {@code Ordered.HIGHEST_PRECEDENCE + 100}，保证鉴权发生在
 * {@code RouteToRequestUrlFilter}(HIGHEST_PRECEDENCE) 之后、
 * {@code NettyRoutingFilter} 之前，即"路由已选定但尚未真正发起转发"的时机。</p>
 */
@Component
public class AuthGlobalFilter implements GlobalFilter, Ordered {

    private static final Logger log = LoggerFactory.getLogger(AuthGlobalFilter.class);

    private static final String TOKEN_HEADER = "X-Auth-Token";

    private static final AntPathMatcher PATH_MATCHER = new AntPathMatcher();

    private final GatewayDemoProperties properties;

    public AuthGlobalFilter(GatewayDemoProperties properties) {
        this.properties = properties;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        ServerHttpRequest request = exchange.getRequest();
        String path = request.getURI().getRawPath();

        // 放行免鉴权路径
        boolean permitted = Arrays.stream(properties.getPermitPaths())
                .anyMatch(pattern -> PATH_MATCHER.match(pattern, path));
        if (permitted) {
            return chain.filter(exchange);
        }

        // 校验 token：这里用简单比对演示，生产环境应替换为 JWT 解析 / 远程鉴权 / Redis 会话
        String token = request.getHeaders().getFirst(TOKEN_HEADER);
        if (!properties.getAuthToken().equals(token)) {
            log.warn("鉴权失败: path={}, method={}, remote={}, tokenPresent={}",
                    path, request.getMethod(), request.getRemoteAddress(), token != null);
            return writeError(exchange, HttpStatus.UNAUTHORIZED, "Unauthorized",
                    "缺少或非法的 " + TOKEN_HEADER + " 请求头");
        }

        // 鉴权通过，把身份信息透传给下游，便于下游做二次校验与审计
        ServerHttpRequest mutatedRequest = request.mutate()
                .header("X-Gateway-Authenticated", "true")
                .header("X-Gateway-Request-Id", exchange.getRequest().getId())
                .build();
        ServerWebExchange mutated = exchange.mutate().request(mutatedRequest).build();

        return chain.filter(mutated);
    }

    /**
     * 直接写出错误响应。
     *
     * <p>注意：网关中直接操作 {@code ServerHttpResponse} 时，务必设置 Content-Type，
     * 否则客户端拿到的响应没有类型信息；同时要先 {@code setComplete()} 标记响应已结束，
     * 避免 Spring 继续尝试写默认响应体。</p>
     */
    private Mono<Void> writeError(ServerWebExchange exchange, HttpStatus status,
                                  String error, String message) {
        ServerHttpResponse response = exchange.getResponse();
        response.setStatusCode(status);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);

        byte[] body = ("{\"error\":\"" + error + "\",\"message\":\"" + message + "\"}")
                .getBytes(StandardCharsets.UTF_8);
        DataBuffer buffer = response.bufferFactory().wrap(body);
        return response.writeWith(Mono.just(buffer));
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 100;
    }
}
