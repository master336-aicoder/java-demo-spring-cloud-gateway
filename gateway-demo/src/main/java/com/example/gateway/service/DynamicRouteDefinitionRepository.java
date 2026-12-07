package com.example.gateway.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.gateway.event.RefreshRoutesEvent;
import org.springframework.cloud.gateway.route.RouteDefinition;
import org.springframework.cloud.gateway.route.RouteDefinitionRepository;
import org.springframework.cloud.gateway.route.RouteDefinitionWriter;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 动态路由仓储：运行时增删改路由并触发刷新。
 *
 * <p><b>痛点：</b>基于 {@code application.yml} 的静态路由，改一条路由就要重启网关，
 * 在多实例部署下更是要滚动重启，运维成本高。</p>
 *
 * <p><b>方案：</b>实现 {@link RouteDefinitionRepository}（= Locator + Writer），
 * 把路由定义存到 Redis / Nacos 配置中心 / 数据库等外部存储，
 * 并在变更后发布 {@link RefreshRoutesEvent}，
 * 触发 {@code CachingRouteLocator} 重建路由缓存，实现热更新。</p>
 *
 * <p>注意接口契约：{@link RouteDefinitionWriter#save} 与
 * {@link RouteDefinitionWriter#delete} 的返回类型都是 {@code Mono<Void>}，
 * 只表示"写入动作已完成"，不返回被写入的对象。</p>
 *
 * <p>本类为便于本地验证，使用内存 Map 模拟外部存储。
 * 生产环境把 {@code routes} 换成 Redis 操作即可，路由热更新链路完全一致。</p>
 */
@Service
public class DynamicRouteDefinitionRepository implements RouteDefinitionRepository {

    private static final Logger log = LoggerFactory.getLogger(DynamicRouteDefinitionRepository.class);

    private final Map<String, RouteDefinition> routes = new ConcurrentHashMap<>();

    private final ApplicationEventPublisher publisher;

    public DynamicRouteDefinitionRepository(ApplicationEventPublisher publisher) {
        this.publisher = publisher;
    }

    @Override
    public Mono<Void> save(Mono<RouteDefinition> route) {
        return route.flatMap(definition -> {
            routes.put(definition.getId(), definition);
            log.info("动态路由已保存: id={}, uri={}", definition.getId(), definition.getUri());
            // 发布刷新事件，CachingRouteLocator 会重新加载所有路由
            publisher.publishEvent(new RefreshRoutesEvent(this));
            return Mono.empty();
        });
    }

    @Override
    public Mono<Void> delete(Mono<String> routeId) {
        return routeId.flatMap(id -> {
            RouteDefinition removed = routes.remove(id);
            if (removed != null) {
                log.info("动态路由已删除: id={}", id);
                publisher.publishEvent(new RefreshRoutesEvent(this));
            }
            return Mono.empty();
        });
    }

    @Override
    public Flux<RouteDefinition> getRouteDefinitions() {
        return Flux.fromIterable(new ArrayList<>(routes.values()));
    }

    /**
     * 供 Web 层调用的刷新方法：手动触发一次路由缓存重建。
     */
    public void refresh() {
        publisher.publishEvent(new RefreshRoutesEvent(this));
        log.info("已发布 RefreshRoutesEvent，路由缓存将被重建");
    }

    /**
     * 判断指定路由是否存在（供 Web 层返回准确的 HTTP 状态码）。
     */
    public boolean exists(String id) {
        return routes.containsKey(id);
    }
}
