package com.example.gateway.config;

import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.gateway.filter.FilterDefinition;
import org.springframework.cloud.gateway.filter.ratelimit.AbstractRateLimiter;
import org.springframework.cloud.gateway.route.RouteDefinition;
import org.springframework.cloud.gateway.route.RouteDefinitionLocator;
import org.springframework.cloud.gateway.support.ConfigurationService;
import reactor.core.publisher.Mono;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 内存令牌桶限流器（自实现 {@code RateLimiter}）。
 *
 * <p><b>为什么需要自己实现：</b>Spring Cloud Gateway 4.1.9 内置的限流实现只有
 * {@code RedisRateLimiter}（依赖 {@code spring-boot-starter-data-redis-reactive}），
 * 并<b>没有</b>提供内存版本。也就是说，光引入
 * {@code spring-cloud-starter-gateway} 想用 {@code RequestRateLimiter} 过滤器，
 * 必须自己提供一个 {@code RateLimiter} Bean，否则过滤器不会被注册，
 * 启动时直接报：</p>
 * <pre>
 *   Unable to find GatewayFilterFactory with name RequestRateLimiter
 * </pre>
 *
 * <p><b>令牌桶算法：</b>每个限流键（key）对应一个桶，桶里存令牌。
 * 令牌以 {@code replenishRate} 个/秒的速度匀速补充，但总量不超过
 * {@code burstCapacity}。请求到达时尝试取 {@code requestedTokens} 个令牌：</p>
 * <ul>
 *   <li>取到 → 放行（{@code isAllowed = true}）；</li>
 *   <li>取不到 → 限流（{@code isAllowed = false}），网关返回 429。</li>
 * </ul>
 *
 * <p><b>参数从哪来（重要坑点）：</b>父类 {@link AbstractRateLimiter} 依赖
 * {@code FilterArgsEvent} 事件来获取路由上的限流参数。该事件由
 * {@code RouteDefinitionRouteLocator} 在加载路由时发布，
 * 而自定义 {@code RateLimiter} Bean 很可能在此之后才被创建，
 * 导致事件丢失、路由级参数（如 {@code replenish-rate: 10}）<b>静默失效</b>——
 * 表现为限流"能跑"但一直用默认值 1，看起来一切正常，实则配置没生效。</p>
 * <p>因此本实现采用<b>双通道</b>：</p>
 * <ol>
 *   <li><b>事件通道</b>：继承父类，收到 {@code FilterArgsEvent} 时由父类完成绑定；</li>
 *   <li><b>兜底通道</b>：在 Bean 初始化阶段（{@link #preloadFallbackConfigs()}，
 *       主线程执行）直接从 {@link RouteDefinitionLocator} 拉取路由定义，
 *       自行解析 {@code RequestRateLimiter} 过滤器的 args。</li>
 * </ol>
 *
 * <p><b>为什么兜底必须在初始化阶段做：</b>{@code isAllowed} 运行在 Reactor 的
 * event-loop 线程（{@code reactor-http-epoll-N}）上，该线程禁止阻塞操作，
 * 调用 {@code block()} 会抛
 * {@code "blocking, which is not supported in thread reactor-http-epoll-N"}。</p>
 *
 * <p><b>适用边界：</b>本实现是<b>单实例</b>限流，多实例部署时每个实例各算各的，
 * 实际总配额会被放大 N 倍。生产环境需要全局精确限流时，
 * 应改用内置的 {@code RedisRateLimiter}（基于 Redis + Lua 保证原子性）。
 * 本示例用内存版是为了零外部依赖地把限流原理讲清楚。</p>
 */
public class InMemoryRateLimiter extends AbstractRateLimiter<InMemoryRateLimiter.Config> {

    private static final Logger log = LoggerFactory.getLogger(InMemoryRateLimiter.class);

    /**
     * RequestRateLimiter 过滤器在路由中的名字。
     */
    private static final String FILTER_NAME = "RequestRateLimiter";

    private static final String REPLENISH_RATE_HEADER = "X-RateLimit-Replenish-Rate";
    private static final String BURST_CAPACITY_HEADER = "X-RateLimit-Burst-Capacity";
    private static final String REQUESTED_TOKENS_HEADER = "X-RateLimit-Requested-Tokens";
    private static final String REMAINING_TOKENS_HEADER = "X-RateLimit-Remaining-Tokens";

    /**
     * 每个限流键对应一个令牌桶。
     */
    private final Map<String, TokenBucket> buckets = new ConcurrentHashMap<>();

    /**
     * 全局默认配置（当某条路由未声明限流参数时兜底）。
     */
    private final Config defaultConfig = new Config();

    /**
     * 路由定义来源，用于兜底解析路由级限流参数。
     */
    private final RouteDefinitionLocator routeDefinitionLocator;

    /**
     * 兜底解析得到的配置缓存：routeId -> Config。
     */
    private final Map<String, Config> fallbackConfigs = new ConcurrentHashMap<>();

    public InMemoryRateLimiter(ConfigurationService configurationService,
                                RouteDefinitionLocator routeDefinitionLocator) {
        // 第二个参数是 configurationPropertyName：
        // AbstractRateLimiter#onApplicationEvent 会用它过滤 args——
        // 只有 args 中 key 以该前缀开头的过滤器参数才会被绑定进来。
        // 这里传空串，表示接受任意前缀的限流参数
        //（RedisRateLimiter 则是 "redis-rate-limiter"，
        //  所以 Redis 版本的 YAML 必须写成 redis-rate-limiter.replenish-rate: 10）。
        super(Config.class, "", configurationService);
        this.routeDefinitionLocator = routeDefinitionLocator;
    }

    /**
     * 判断是否允许本次请求通过。
     *
     * <p><b>参数顺序务必注意</b>（4.1.9 实测）：</p>
     * <ul>
     *   <li>{@code id} —— <b>路由 ID</b>（如 {@code product-service}），
     *       用于查该路由上的限流参数；</li>
     *   <li>{@code requestId} —— <b>限流键</b>（由 KeyResolver 解析得出，
     *       如 {@code ip:127.0.0.1}），决定令牌桶的归属。</li>
     * </ul>
     * <p>与 {@code RedisRateLimiter} 的用法保持一致。</p>
     */
    @Override
    public Mono<Response> isAllowed(String id, String requestId) {
        // id 是路由 ID，用它查路由级限流参数
        Config effective = resolveConfig(id);
        // requestId 是限流键，用它定位令牌桶
        String limitKey = requestId;

        TokenBucket bucket = buckets.computeIfAbsent(limitKey, key -> new TokenBucket(effective));
        bucket.update(effective);

        boolean allowed = bucket.tryAcquire(effective.getRequestedTokens());
        int remaining = bucket.remaining();

        Map<String, String> headers = new HashMap<>();
        headers.put(REPLENISH_RATE_HEADER, String.valueOf(effective.getReplenishRate()));
        headers.put(BURST_CAPACITY_HEADER, String.valueOf(effective.getBurstCapacity()));
        headers.put(REQUESTED_TOKENS_HEADER, String.valueOf(effective.getRequestedTokens()));
        headers.put(REMAINING_TOKENS_HEADER, String.valueOf(remaining));

        // Response 的构造函数一次性接收 allowed 标志与响应头
        return Mono.just(new Response(allowed, headers));
    }

    /**
     * 解析本次请求生效的限流参数。
     *
     * <p>优先取事件通道写入的配置（{@code getConfig()}，key 为 routeId）；
     * 取不到时走兜底通道，从路由定义中自行解析。</p>
     */
    private Config resolveConfig(String routeId) {
        Map<String, Config> routeConfigs = getConfig();
        if (routeConfigs != null) {
            Config routeConfig = routeConfigs.get(routeId);
            if (routeConfig != null) {
                return routeConfig;
            }
        }
        Config fallback = fallbackConfigs.get(routeId);
        return fallback != null ? fallback : defaultConfig;
    }

    /**
     * 预加载兜底配置。
     *
     * <p><b>为什么在初始化时加载：</b>{@code isAllowed} 是在 Reactor 的
     * event-loop 线程（{@code reactor-http-epoll-N}）上被调用的，
     * 该线程禁止阻塞操作（{@code block()} 会抛
     * "blocking, which is not supported in thread reactor-http-epoll-N"）。
     * 因此路由定义的拉取必须提前完成，不能在请求线程里做。</p>
     *
     * <p>这里用 {@code subscribe} 而不是 {@code block()}：
     * {@code subscribe()} 在非 event-loop 线程（如主线程）调用是安全的。</p>
     */
    @PostConstruct
    public void preloadFallbackConfigs() {
        try {
            routeDefinitionLocator.getRouteDefinitions()
                    .collectList()
                    .subscribe(definitions -> {
                        log.info("兜底加载路由定义: count={}", definitions.size());
                        parseRouteDefinitions(definitions);
                    }, error -> log.warn("兜底加载路由定义失败: {}", error.getMessage()));
        } catch (Exception e) {
            log.warn("兜底加载路由定义异常: {}", e.getMessage());
        }
    }

    /**
     * 兜底解析：从路由定义中找到 {@code RequestRateLimiter} 过滤器，
     * 直接读取它的 args 构造 {@link Config}。
     */
    private void parseRouteDefinitions(List<RouteDefinition> definitions) {
        for (RouteDefinition definition : definitions) {
            if (definition.getFilters() == null) {
                continue;
            }
            for (FilterDefinition filter : definition.getFilters()) {
                if (!FILTER_NAME.equalsIgnoreCase(filter.getName())) {
                    continue;
                }
                Config config = new Config();
                Map<String, String> args = filter.getArgs();
                if (args != null) {
                    config.setReplenishRate(intOf(args.get("replenish-rate"), config.getReplenishRate()));
                    config.setBurstCapacity(intOf(args.get("burst-capacity"), config.getBurstCapacity()));
                    config.setRequestedTokens(intOf(args.get("requested-tokens"), config.getRequestedTokens()));
                }
                fallbackConfigs.put(definition.getId(), config);
                log.info("兜底解析到路由 {} 的限流参数: replenishRate={}, burstCapacity={}, requestedTokens={}",
                        definition.getId(), config.getReplenishRate(), config.getBurstCapacity(),
                        config.getRequestedTokens());
            }
        }
    }

    private int intOf(String value, int defaultValue) {
        if (value == null || value.isBlank()) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    /**
     * 设置全局默认参数（可通过配置注入）。
     */
    public void setDefaultConfig(Config defaultConfig) {
        this.defaultConfig.setReplenishRate(defaultConfig.getReplenishRate());
        this.defaultConfig.setBurstCapacity(defaultConfig.getBurstCapacity());
        this.defaultConfig.setRequestedTokens(defaultConfig.getRequestedTokens());
    }

    /**
     * 令牌桶。
     *
     * <p>用 {@code synchronized} 保证"补充令牌"与"扣减令牌"的原子性；
     * 这里单次操作极短，锁竞争可以接受。若追求极致吞吐，
     * 可换成 Redis + Lua 脚本。</p>
     */
    private static final class TokenBucket {

        private double tokens;

        private long lastRefillNanos;

        TokenBucket(Config config) {
            this.tokens = config.getBurstCapacity();
            this.lastRefillNanos = System.nanoTime();
        }

        synchronized void update(Config config) {
            long now = System.nanoTime();
            long elapsedNanos = now - lastRefillNanos;
            if (elapsedNanos <= 0) {
                return;
            }
            double elapsedSeconds = elapsedNanos / 1_000_000_000.0;
            double replenished = elapsedSeconds * config.getReplenishRate();
            tokens = Math.min(config.getBurstCapacity(), tokens + replenished);
            lastRefillNanos = now;
        }

        synchronized boolean tryAcquire(int requestedTokens) {
            if (tokens >= requestedTokens) {
                tokens -= requestedTokens;
                return true;
            }
            return false;
        }

        synchronized int remaining() {
            return (int) Math.floor(tokens);
        }
    }

    /**
     * 限流配置，对应 YAML 中的
     * {@code replenish-rate / burst-capacity / requested-tokens}。
     */
    public static class Config {

        /**
         * 每秒补充的令牌数。
         */
        private int replenishRate = 1;

        /**
         * 桶容量上限，也即允许的突发流量。
         */
        private int burstCapacity = 1;

        /**
         * 单个请求需要的令牌数。
         */
        private int requestedTokens = 1;

        public int getReplenishRate() {
            return replenishRate;
        }

        public void setReplenishRate(int replenishRate) {
            this.replenishRate = replenishRate;
        }

        public int getBurstCapacity() {
            return burstCapacity;
        }

        public void setBurstCapacity(int burstCapacity) {
            this.burstCapacity = burstCapacity;
        }

        public int getRequestedTokens() {
            return requestedTokens;
        }

        public void setRequestedTokens(int requestedTokens) {
            this.requestedTokens = requestedTokens;
        }
    }
}
