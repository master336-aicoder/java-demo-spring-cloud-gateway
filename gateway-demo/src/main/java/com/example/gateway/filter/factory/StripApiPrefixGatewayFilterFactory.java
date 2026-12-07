package com.example.gateway.filter.factory;

import org.springframework.cloud.gateway.filter.GatewayFilter;
import org.springframework.cloud.gateway.filter.factory.AbstractGatewayFilterFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;

import java.util.List;

/**
 * 自定义 GatewayFilterFactory：剥离路径前缀。
 *
 * <p>演示 Spring Cloud Gateway 过滤器工厂的三个关键要素：</p>
 * <ol>
 *   <li>{@code Config} 内部类：承载可配置参数，通过 setter 绑定 YAML/DSL 参数；</li>
 *   <li>{@code apply(Config)}：工厂方法，返回真正的 {@link GatewayFilter}；</li>
 *   <li>{@code shortcutFieldOrder()}：声明"快捷配置"（shortcut）的参数顺序，
 *       使配置文件里可以直接写 {@code - StripApiPrefix=/api,/} 这种简写形式。</li>
 * </ol>
 *
 * <p><b>命名规则（高频踩坑点）：</b>Spring Cloud Gateway 通过
 * {@code NameUtils.normalizeFilterFactoryName} 解析 YAML 中 {@code filters} 里可用的名字，
 * 其实现是：<b>把类名中的 {@code "GatewayFilterFactory"} 字样替换为空字符串</b>。</p>
 * <p>所以类名<b>必须</b>以 {@code GatewayFilterFactory} 结尾，
 * 否则替换后仍带着 {@code FilterFactory} 后缀，YAML 里就会报
 * {@code Unable to find GatewayFilterFactory with name XXX}。</p>
 * <ul>
 *   <li>{@code StripApiPrefixGatewayFilterFactory} → YAML 中写 {@code StripApiPrefix} ✓</li>
 *   <li>{@code StripApiPrefixFilterFactory} → 实际会变成 {@code StripApiPrefixFilterFactory} ✗</li>
 * </ul>
 *
 * <p>此外，{@code filters} 列表里的<b>快捷写法</b>（如 {@code - StripApiPrefix=/api,/}）
 * 依赖 {@code shortcutFieldOrder()} 声明的参数顺序，
 * {@code AbstractGatewayFilterFactory} 已通过 {@code GatewayFilterFactory}
 * 接口继承了 {@code ShortcutConfigurable}，因此直接覆写该方法即可。</p>
 *
 * <p>实现细节：用 {@code ServerHttpRequest.Builder#path(String)} 修改路径。
 * 注意只改 path 而不动 query string，{@code Builder#path} 会保留原有查询参数，
 * 这与 {@code RewritePath} 内置过滤器的行为一致。</p>
 */
@Component
public class StripApiPrefixGatewayFilterFactory extends AbstractGatewayFilterFactory<StripApiPrefixGatewayFilterFactory.Config> {

    public StripApiPrefixGatewayFilterFactory() {
        super(Config.class);
    }

    @Override
    public GatewayFilter apply(Config config) {
        return (exchange, chain) -> {
            String path = exchange.getRequest().getURI().getRawPath();
            String prefix = config.getPrefix();
            String replacement = config.getReplacement();

            if (path == null || prefix == null || prefix.isEmpty() || !path.startsWith(prefix)) {
                return chain.filter(exchange);
            }

            String stripped = path.substring(prefix.length());
            String newPath = replacement + stripped;
            if (newPath.isEmpty()) {
                newPath = "/";
            }
            // newPath 被重新赋值过，不能直接在 lambda 里引用，
            // 必须先赋给一个 effectively final 的局部变量
            final String finalPath = newPath;

            ServerWebExchange mutated = exchange.mutate()
                    .request(request -> request.path(finalPath))
                    .build();

            return chain.filter(mutated);
        };
    }

    /**
     * 快捷配置顺序：配置文件中可写 {@code - StripApiPrefix=/api,/v2}，
     * 第一个是 prefix，第二个是 replacement。
     */
    @Override
    public List<String> shortcutFieldOrder() {
        return List.of("prefix", "replacement");
    }

    /**
     * 过滤器配置项。
     */
    public static class Config {

        /**
         * 需要被剥离的路径前缀，例如 {@code /api}。
         */
        private String prefix = "/api";

        /**
         * 剥离后替换成的前缀，例如 {@code /}。
         */
        private String replacement = "/";

        public String getPrefix() {
            return prefix;
        }

        public void setPrefix(String prefix) {
            this.prefix = prefix;
        }

        public String getReplacement() {
            return replacement;
        }

        public void setReplacement(String replacement) {
            this.replacement = replacement;
        }
    }
}
