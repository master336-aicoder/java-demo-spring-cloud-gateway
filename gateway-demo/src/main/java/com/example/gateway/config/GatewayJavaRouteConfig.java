package com.example.gateway.config;

import com.example.gateway.filter.factory.RequestLogGatewayFilterFactory;
import com.example.gateway.filter.factory.StripApiPrefixGatewayFilterFactory;
import org.springframework.cloud.gateway.route.RouteLocator;
import org.springframework.cloud.gateway.route.builder.RouteLocatorBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/**
 * 以 Java DSL（代码）方式定义路由。
 *
 * <p>与 {@code application.yml} 中的 {@code spring.cloud.gateway.routes[]} 等价，
 * 二者最终都会被解析成同一个 {@code RouteDefinition}，再由
 * {@code RouteDefinitionRouteLocator} 转成 {@code Route} 对象。
 * 代码 DSL 的优势：可以做条件判断、循环生成路由、接入外部配置中心。</p>
 *
 * <p><b>DSL 方法链的类型关系（基于 4.1.9 字节码实测）：</b></p>
 * <pre>
 *   PredicateSpec.path(...)      -> BooleanSpec
 *   BooleanSpec.header(...)      -> BooleanSpec
 *   BooleanSpec.filters(fn)      -> UriSpec        // fn: Function&lt;GatewayFilterSpec, UriSpec&gt;
 *   UriSpec.uri(String)          -> Buildable&lt;Route&gt;
 *   Buildable&lt;Route&gt;.build()  -> Route
 * </pre>
 * <p>因此唯一可行的调用顺序是：<b>断言 → filters → uri</b>，
 * 并且 route(...) 的 lambda 直接以 {@code uri(...)} 结尾（它返回
 * {@code Buildable<Route>}，正好匹配 lambda 要求的返回类型），<b>不要</b>再链
 * {@code .build()}——{@code build()} 返回的是 {@code Route} 而非
 * {@code Buildable<Route>}，会报 "bad return type in lambda expression"。</p>
 *
 * <p>另外注意 {@code filters} 的参数类型是 {@code Function} 而非 {@code Consumer}，
 * 所以 lambda <b>必须有返回值</b>——返回 {@code f}（{@code GatewayFilterSpec}
 * 本身是 {@code UriSpec} 的子类）即可。</p>
 *
 * <p>注意：Java DSL 定义的路由 {@code order} 默认是 0，而 YAML 中显式声明的路由
 * 若未指定 order 同样是 0。两者的相对顺序由 {@code RouteDefinitionRouteLocator}
 * 内部的排序规则决定（order 升序，同 order 按注入顺序）。因此生产中
 * 强烈建议显式指定 {@code order}，避免路由匹配顺序不确定。</p>
 */
@Configuration
public class GatewayJavaRouteConfig {

    /**
     * 使用代码定义的一条路由：把 {@code /java-dsl/**} 转发到 mock 服务，
     * 并演示自定义 FilterFactory 的用法。
     *
     * <p>{@code order} 设为 -10，保证它排在 YAML 路由之前被优先匹配，
     * 从而直观展示"路由顺序即优先级"这一原理。</p>
     */
    @Bean
    public RouteLocator javaDslRouteLocator(RouteLocatorBuilder builder,
                                             Environment environment,
                                             RequestLogGatewayFilterFactory requestLogFilterFactory,
                                             StripApiPrefixGatewayFilterFactory stripApiPrefixFilterFactory) {
        String mockBaseUrl = environment.getProperty("gateway.demo.mock-base-url", "http://127.0.0.1:9001");
        return builder.routes()
                .route("java-dsl-route", r -> r
                        .order(-10)
                        .path("/java-dsl/**")
                        // 断言：必须带 X-Env=dev 头，否则不匹配该路由
                        .and()
                        .header("X-Env", "dev")
                        // 过滤器：lambda 必须返回值，这里返回 f 自身
                        .filters(f -> {
                            f.filter(stripApiPrefixFilterFactory.apply(config -> {
                                config.setPrefix("/java-dsl");
                                config.setReplacement("/");
                            }));
                            f.filter(requestLogFilterFactory.apply(config -> {
                                config.setTag("JAVA-DSL");
                            }));
                            return f;
                        })
                        // uri 在 filters 之后调用；uri 返回 Buildable<Route>，
                        // 正好满足 route(...) lambda 的返回类型要求，无需再调 build()
                        .uri(mockBaseUrl + "/api"))
                .build();
    }
}
