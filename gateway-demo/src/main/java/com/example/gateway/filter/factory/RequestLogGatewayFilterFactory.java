package com.example.gateway.filter.factory;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.gateway.filter.GatewayFilter;
import org.springframework.cloud.gateway.filter.factory.AbstractGatewayFilterFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.util.List;

/**
 * 自定义 GatewayFilterFactory：路由级访问日志。
 *
 * <p>与 {@link com.example.gateway.filter.AccessLogGlobalFilter} 的区别：
 * GlobalFilter 对<b>所有</b>路由生效且无法按路由差异化配置；
 * 而 GatewayFilterFactory 生成的过滤器<b>只挂在指定路由上</b>，
 * 且可以通过 {@code Config} 给每条路由传入不同参数。这正是"路由级可观测性"的正确做法。</p>
 */
@Component
public class RequestLogGatewayFilterFactory extends AbstractGatewayFilterFactory<RequestLogGatewayFilterFactory.Config> {

    private static final Logger log = LoggerFactory.getLogger(RequestLogGatewayFilterFactory.class);

    public RequestLogGatewayFilterFactory() {
        super(Config.class);
    }

    @Override
    public GatewayFilter apply(Config config) {
        return (exchange, chain) -> {
            String path = exchange.getRequest().getURI().getRawPath();
            log.info("[ROUTE-LOG][{}] -> {}", config.getTag(), path);
            // 把标记写入 attribute，便于后续过滤器或日志读取
            exchange.getAttributes().put("gateway.demo.route.tag", config.getTag());
            return chain.filter(exchange);
        };
    }

    @Override
    public List<String> shortcutFieldOrder() {
        // 快捷写法：- RequestLog=MY-TAG
        return List.of("tag");
    }

    /**
     * 过滤器配置。
     */
    public static class Config {

        /**
         * 路由标记，用于区分日志来源。
         */
        private String tag = "DEFAULT";

        public String getTag() {
            return tag;
        }

        public void setTag(String tag) {
            this.tag = tag;
        }
    }
}
