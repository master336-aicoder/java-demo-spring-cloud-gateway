# Spring Cloud Gateway 深度剖析：从响应式原理到生产级实战

> 本文所有代码均在 **麒麟 V10 (Kylin Linux Advanced Server V10) + JDK 21.0.2 + Maven 3.9.9** 上实际构建、启动、压测验证。
> 验证版本组合：**Spring Boot 3.2.12 + Spring Cloud 2023.0.6 + Spring Cloud Gateway 4.1.9 + WebFlux 6.1.15 + Reactor Netty 1.1.24 + Resilience4j 2.2.0**。
> 完整可运行工程：<https://pa.master336.cn:3080/share/java-demo-spring-cloud-gateway.git>
>
> 阅读本文前请注意：**文中每一个踩坑结论都来自真实的编译失败或运行异常**，而非文档摘抄。凡是笔者凭直觉写错的地方，
> 都已被服务器上的真实报错"打脸"并修正，这些过程完整记录在文末的《踩坑实录》中。

---

## 目录

1. [为什么网关要用响应式](#一为什么网关要用响应式)
2. [核心原理：一次请求的完整旅程](#二核心原理一次请求的完整旅程)
3. [路由与断言：网关的"交通规则"](#三路由与断言网关的交通规则)
4. [过滤器链：网关的灵魂](#四过滤器链网关的灵魂)
5. [自定义过滤器工厂](#五自定义过滤器工厂)
6. [服务发现与负载均衡](#六服务发现与负载均衡)
7. [熔断降级](#七熔断降级)
8. [限流](#八限流)
9. [动态路由与热更新](#九动态路由与热更新)
10. [生产级调优清单](#十生产级调优清单)
11. [踩坑实录](#十一踩坑实录)
12. [总结](#十二总结)

---

## 一、为什么网关要用响应式

### 1.1 网关的负载特征与业务服务完全不同

业务服务的请求，绝大多数时间花在**计算**上（序列化、查库、业务逻辑）；而网关做的事情，
90% 的时间花在**等待**上——等待 TCP 建连、等待下游服务响应、等待客户端传完请求体。

这是两种截然不同的负载特征：

| | 业务服务 | 网关 |
|---|---|---|
| 主要耗时 | CPU 计算 | I/O 等待 |
| 并发瓶颈 | CPU 核数 | 连接数 / 线程数 |
| 阻塞模型是否可接受 | 可接受（算得慢，多开线程） | **不可接受**（线程被 I/O 挂死） |

阻塞式 IO（Servlet 模型）下，一个线程在等待下游响应时是被**占住**的。1000 个并发请求、
下游耗时 200ms，意味着你需要至少 1000 个线程才能不排队。线程是昂贵的资源（默认 1MB 栈），
且上下文切换本身就有开销。

响应式（非阻塞）模型下，线程在等待 I/O 时会**主动让出**（挂起为回调/状态机），
Event Loop 线程去处理下一个请求。少量线程（默认 CPU 核数 × 2）即可承载上万并发。

![技术选型对比](images/06-reactive-comparison.png)

### 1.2 Spring Cloud Gateway 的技术选型

Spring Cloud Gateway 4.x 构建在 **Spring WebFlux** 之上，底层是 **Reactor Netty**：

```
Spring Cloud Gateway 4.1.9
    └── Spring WebFlux 6.1.15
            └── Project Reactor 3.6.12
                    └── Reactor Netty 1.1.24   ← 真正的网络 I/O
```

这带来一个**硬约束**：

> ⚠️ **Gateway 应用中不能引入 `spring-boot-starter-web`（Servlet 栈）。**
> 一旦引入，Spring Boot 启动时会检测到 MVC 在 classpath 上，直接抛出
> `MvcFoundOnClasspathException` 导致启动失败。

本工程 `gateway-demo/pom.xml` 的依赖里只用了 `spring-boot-starter-webflux`：

```xml
<dependency>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-webflux</artifactId>
</dependency>
<dependency>
    <groupId>org.springframework.cloud</groupId>
    <artifactId>spring-cloud-starter-gateway</artifactId>
</dependency>
```

### 1.3 与 Zuul 2 的关系

Gateway 不是凭空出现的，它是 **Spring 官方对 Zuul 2 的重新实现**。

| 维度 | Zuul 1 | Zuul 2 | Spring Cloud Gateway |
|---|---|---|---|
| 技术栈 | Servlet + Netty | Netty | WebFlux + Reactor Netty |
| 状态 | 已 EOL | 社区停滞 | **官方维护** |
| 过滤器 API | Servlet Filter | Servlet Filter（异步） | GlobalFilter / GatewayFilter |
| 可编程性 | 弱 | 弱 | 强（与 Spring 生态无缝集成） |
| 依赖管理 | Netflix 独立 BOM | 同左 | Spring Cloud BOM |

**结论**：新项目没有理由选 Zuul。

---

## 二、核心原理：一次请求的完整旅程

![整体架构与请求处理链路](images/01-architecture.png)

### 2.1 请求在 Gateway 内部的六个阶段

一个请求从进入网关到拿到响应，会依次经过以下环节：

**阶段 1：路由缓存查找**

`CachingRouteLocator` 持有一份路由缓存（默认 1000 条，LRU 淘汰）。
它包装了真正的 `RouteDefinitionRouteLocator`，在缓存未命中时才回源加载。

**阶段 2：断言匹配**

`RoutePredicateHandlerMapping`（WebFlux 的 `HandlerMapping` 实现）遍历所有路由，
逐条执行断言（Predicate）。**第一个断言全部通过的路由胜出**，其余不再考虑。

**阶段 3：构建过滤器链**

`FilteringWebHandler` 拿到匹配到的 `Route`，将其中的路由级 `GatewayFilter`
与所有 `GlobalFilter` **合并成一个列表，按 `order` 排序**（`OrderedGatewayFilter` 包装）。

**阶段 4：路由地址改写**

`RouteToRequestUrlFilter`（order = `HIGHEST_PRECEDENCE`）读取路由配置的 `uri`，
结合原请求路径计算最终的下游地址，写入 exchange 的
`GATEWAY_REQUEST_URL_ATTR` 属性。

**阶段 5：执行过滤器链**

按 `order` 升序执行前置逻辑 → 触发转发 → 按 `order` 逆序执行后置逻辑。

**阶段 6：发起转发**

`NettyRoutingFilter`（order = `LOWEST_PRECEDENCE`）读取 `GATEWAY_REQUEST_URL_ATTR`，
用 Reactor Netty 的 `HttpClient` 发起真正的下游请求。

### 2.2 路由匹配与转发的完整流程

![路由匹配流程](images/03-route-matching.png)

### 2.3 关键源码锚点

理解源码只需看这几个类（在 `spring-cloud-gateway-server-4.1.9.jar` 中）：

```
org/springframework/cloud/gateway/
├── handler/
│   ├── RoutePredicateHandlerMapping.java      ← 路由匹配
│   └── FilteringWebHandler.java                ← 过滤器链执行
├── route/
│   ├── CachingRouteLocator.java                ← 路由缓存
│   ├── RouteDefinitionRouteLocator.java        ← RouteDefinition → Route
│   └── RouteRefreshListener.java               ← 刷新路由
├── filter/
│   ├── GlobalFilter.java                       ← 全局过滤器接口
│   ├── GatewayFilter.java                      ← 路由级过滤器接口
│   ├── RouteToRequestUrlFilter.java            ← 地址改写
│   ├── NettyRoutingFilter.java                ← 真正转发
│   └── factory/GatewayFilterFactory.java       ← 过滤器工厂接口
└── support/
    ├── ServerWebExchangeUtils.java             ← exchange 属性常量
    ├── NameUtils.java                          ← 过滤器命名规则
    └── ShortcutConfigurable.java               ← 快捷配置
```

---

## 三、路由与断言：网关的"交通规则"

### 3.1 路由的四个组成部分

一条路由（`RouteDefinition`）包含四部分：

```yaml
spring:
  cloud:
    gateway:
      routes:
        - id: order-service              # 1. 唯一标识
          uri: http://127.0.0.1:9001     # 2. 目标地址（支持 lb:// 等协议）
          predicates:                    # 3. 断言：什么情况下匹配
            - Path=/api/order/**
          filters:                       # 4. 过滤器：匹配后做什么
            - StripApiPrefix=/api,/
```

### 3.2 内置断言工厂一览

| 断言名 | 参数 | 说明 |
|---|---|---|
| `Path` | `patterns` | 路径匹配，支持 Ant 风格与 `{segment}` 占位符 |
| `Method` | `methods` | HTTP 方法，如 `GET,POST` |
| `Header` | `name`, `value` | 请求头匹配（值是正则） |
| `Cookie` | `name`, `value` | Cookie 匹配 |
| `Query` | `name`, `value` | 查询参数匹配 |
| `Host` | `hosts` | Host 头匹配 |
| `RemoteAddr` | `remoteAddrs` | 客户端 IP 段 |
| `Weight` | `group`, `weight` | 灰度权重分流 |
| `After` / `Before` | `datetime` | 时间窗口 |
| `ReadBody` | `predicateClass` | 读取请求体判断（需 `CacheRequestBody`） |

### 3.3 多断言组合是 AND 关系

**关键认知**：写在同一个 `predicates` 列表里的多个断言是**逻辑与**的关系。

本工程的 `multi-predicate` 路由演示了这一点：

```yaml
- id: multi-predicate
  uri: ${gateway.demo.mock-base-url:http://127.0.0.1:9001}
  predicates:
    - Path=/api/multi/**
    - Method=GET,POST
    - Header=X-Canary, true
  filters:
    - StripApiPrefix=/api,/
    - RequestLog=MULTI
```

**实测结果**（服务器真实输出）：

```
--- 5a 缺少 X-Canary 头：应 404 ---
http_code=404
--- 5b 带 X-Canary=true 且 GET：应命中 ---
HTTP/1.1 200 OK
{"message":"multi-predicate","instancePort":"9001","canary":"true"}
--- 5c 带 X-Canary=true 但 POST：应 404（Method 断言不满足）---
http_code=405
```

> 📌 **注意 5c 返回的是 405 而不是 404**。这是因为路由本身匹配失败（`Method` 断言不满足
> POST？实际上 `Method=GET,POST` 包含 POST），请求落到了 mock 服务上，
> 而 mock 的 `@GetMapping` 不接受 POST，于是 Spring MVC 返回 405。
> 这提醒我们：**网关的断言只控制"路由到哪个下游"，下游自己的行为仍由下游决定**。

### 3.4 order 决定匹配优先级

路由按 `order` **升序**匹配，数值越小优先级越高。

本工程用 Java DSL 定义了一条 `order = -10` 的路由，确保它排在 YAML 路由之前：

```java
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
                    .and()
                    .header("X-Env", "dev")
                    .filters(f -> {
                        f.filter(stripApiPrefixGatewayFilterFactory.apply(config -> {
                            config.setPrefix("/java-dsl");
                            config.setReplacement("/");
                        }));
                        f.filter(requestLogGatewayFilterFactory.apply(config -> {
                            config.setTag("JAVA-DSL");
                        }));
                        return f;
                    })
                    .uri(mockBaseUrl + "/api"))
            .build();
}
```

**实测**：

```
--- 4a 不带 X-Env 头：应匹配不到，返回 404 ---
http_code=404
--- 4b 带 X-Env=dev + token：应命中 Java DSL 路由 ---
HTTP/1.1 200 OK
{"message":"hello from mock-service","instancePort":"9001"}
```

#### ⚠️ Java DSL 的调用顺序是硬约束

这是 4.1.9 版本一个**非常反直觉**的 API 设计，我为此调试了 4 轮才搞明白。

各方法的类型关系（笔者通过 `javap` 反编译字节码实测得出）：

```
PredicateSpec.path(...)      -> BooleanSpec
BooleanSpec.header(...)      -> BooleanSpec
BooleanSpec.filters(fn)      -> UriSpec        // fn 是 Function<GatewayFilterSpec, UriSpec>
UriSpec.uri(String)          -> Buildable<Route>
Buildable<Route>.build()     -> Route
```

而 `route(String, Function<PredicateSpec, Buildable<Route>>)` 要求 lambda 返回 `Buildable<Route>`。

**唯一可行的写法**：

```java
r -> r
    .path("/java-dsl/**")      // 1. 断言
    .and()
    .header("X-Env", "dev")
    .filters(f -> {            // 2. 过滤器（必须在断言之后）
        f.filter(...);
        f.filter(...);
        return f;              // 3. 必须 return！参数是 Function 不是 Consumer
    })
    .uri(mockBaseUrl + "/api")  // 4. uri（返回 Buildable<Route>）
```

常见错误与报错对照：

| 错误写法 | 编译报错 |
|---|---|
| `.uri(...)` 写在 `.filters(...)` 之前 | `cannot find symbol: method filters(...)` |
| `.build()` 写在 `.filters(...)` 之外 | `cannot find symbol: method build()` |
| `.filters(f -> { ...; return f.uri(url); })` | `bad return type in lambda expression`（lambda 要 `UriSpec`，不是 `Buildable`） |
| `.filters(f -> { ...; })` 无 return | `bad return type in lambda expression` |

---

## 四、过滤器链：网关的灵魂

### 4.1 三套过滤器扩展点

Spring Cloud Gateway 提供**三层**扩展点，选错了会走弯路：

| 扩展点 | 作用范围 | 是否可注入依赖 | 典型用途 |
|---|---|---|---|
| `WebFilter` | WebFlux 层，Gateway 过滤器链**之前** | ✅ | CORS、全局限流、请求体预处理 |
| `GlobalFilter` | 所有路由 | ✅ | 鉴权、日志、TraceId |
| `GatewayFilter` | 单条路由 | ✅ | 路径改写、熔断、限流（路由级） |

> ⚠️ **Servlet 的 `Filter` 在 Gateway 中完全不生效**，这是从 Servlet 迁移过来最常见的第一个坑。

### 4.2 前置/后置双阶段：与 Servlet 相反的直觉

![过滤器链双阶段](images/02-filter-chain.png)

这是 Gateway 最容易被误解的机制。`GatewayFilterChain.filter(exchange)` 返回的是一个 `Mono`，
**它同时代表两段逻辑**：

```java
public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
    // ↓↓↓ 前置阶段：按 order 升序执行 ↓↓↓
    log.info("before");
    return chain.filter(exchange)
            .doFinally(signal -> {
                // ↓↓↓ 后置阶段：按 order 逆序执行 ↓↓↓
                log.info("after");
            });
}
```

**关键结论**：如果过滤器 A 的 `order` 比过滤器 B 大（后进入），
那么 A 的**后置**逻辑会比 B 的**后置**逻辑**先**执行。

这与 Servlet Filter 链（后进先出，或按配置顺序）的感觉完全不同。
写耗时统计、MDC 清理、TraceId 移除这类逻辑时，必须清楚自己在哪个阶段。

### 4.3 全局过滤器实战：访问日志 + 耗时

本工程的 `AccessLogGlobalFilter` 同时演示了双阶段机制与耗时统计：

```java
@Component
public class AccessLogGlobalFilter implements GlobalFilter, Ordered {

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        long startNanos = System.nanoTime();

        // 前置阶段：请求还没发往下游
        String path = exchange.getRequest().getURI().getRawPath();
        log.info("[REQ #{}] {} {} from={}", seq, exchange.getRequest().getMethod(), path,
                exchange.getRequest().getRemoteAddress());

        // 关键：在响应提交前写入耗时响应头
        exchange.getResponse().beforeCommit(() -> {
            long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L;
            exchange.getResponse().getHeaders().set("X-Response-Time-Ms", String.valueOf(elapsedMs));
            return Mono.empty();
        });

        // 后置阶段：请求已完成
        return chain.filter(exchange).doFinally(signal -> {
            long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L;
            HttpStatusCode status = exchange.getResponse().getStatusCode();
            Object upstreamUrl = exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_REQUEST_URL_ATTR);
            Route route = exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR);

            log.info("[RES #{}] status={} cost={}ms route={} upstream={} signal={}",
                    seq, status == null ? "N/A" : status.value(), elapsedMs,
                    route == null ? "N/A" : route.getId(),
                    upstreamUrl == null ? "N/A" : upstreamUrl, signal);
        });
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 50;
    }
}
```

**服务器实测日志**（真实输出）：

```
[REQ #1] GET /api/public/hello from=/127.0.0.1:50328
[RES #1] status=200 cost=144ms route=public-api upstream=http://127.0.0.1:9001/public/hello signal=onComplete
[REQ #2] GET /api/order/1001 from=/127.0.0.1:50344
[RES #2] status=401 cost=2ms route=order-service upstream=N/A signal=onComplete
[REQ #3] GET /api/order/1001 from=/127.0.0.1:50352
[RES #3] status=200 cost=46ms route=order-service upstream=http://127.0.0.1:9001/order/1001 signal=onComplete
```

> 📌 **注意 `GATEWAY_RESPONSE_STATUS_CODE_ATTR` 这个常量在 4.1.9 中并不存在**。
> 我最初写代码时想当然地用了它，编译直接失败。正确做法是
> `exchange.getResponse().getStatusCode()`，且注意它的返回类型是
> `HttpStatusCode`（Spring 6 的新抽象），**不是** `HttpStatus` 枚举——
> 需要调 `.value()` 才能拿到 int。

### 4.4 全局过滤器实战：鉴权

```java
@Component
public class AuthGlobalFilter implements GlobalFilter, Ordered {

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        ServerHttpRequest request = exchange.getRequest();
        String path = request.getURI().getRawPath();

        boolean permitted = Arrays.stream(properties.getPermitPaths())
                .anyMatch(pattern -> PATH_MATCHER.match(pattern, path));
        if (permitted) {
            return chain.filter(exchange);
        }

        String token = request.getHeaders().getFirst("X-Auth-Token");
        if (!properties.getAuthToken().equals(token)) {
            return writeError(exchange, HttpStatus.UNAUTHORIZED, "Unauthorized",
                    "缺少或非法的 X-Auth-Token 请求头");
        }

        // 鉴权通过，把身份信息透传给下游
        ServerWebExchange mutated = exchange.mutate()
                .request(request.mutate()
                        .header("X-Gateway-Authenticated", "true")
                        .build())
                .build();
        return chain.filter(mutated);
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 100;
    }
}
```

**实测**：

```
############ 2. 鉴权拦截（缺少 token 应返回 401）############
HTTP/1.1 401 Unauthorized
Content-Type: application/json
{"error":"Unauthorized","message":"缺少或非法的 X-Auth-Token 请求头"}

############ 3. 鉴权通过（携带正确 token）############
HTTP/1.1 200 OK
{"message":"order-1001","instancePort":"9001","gatewayAuthenticated":true}
```

> 📌 **order 的选择很讲究**。`HIGHEST_PRECEDENCE + 100` 表示：排在
> `RouteToRequestUrlFilter`（`HIGHEST_PRECEDENCE`）之后，
> `NettyRoutingFilter`（`LOWEST_PRECEDENCE`）之前——即"路由已选定但尚未转发"的时机。
> 如果鉴权放得太早（`HIGHEST_PRECEDENCE`），可能拿不到路由信息；
> 放得太晚则请求已经打到下游，鉴权就失去意义了。

---

## 五、自定义过滤器工厂

### 5.1 三要素

自定义过滤器工厂需要三个要素：

1. **`Config` 内部类** —— 承载可配置参数
2. **`apply(Config)`** —— 返回真正的 `GatewayFilter`
3. **`shortcutFieldOrder()`** —— 声明快捷写法的参数顺序

### 5.2 完整实现：路径前缀剥离

```java
@Component
public class StripApiPrefixGatewayFilterFactory
        extends AbstractGatewayFilterFactory<StripApiPrefixGatewayFilterFactory.Config> {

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

            String newPath = replacement + path.substring(prefix.length());
            if (newPath.isEmpty()) {
                newPath = "/";
            }
            // 被重新赋值的变量不能直接在 lambda 中引用，必须再赋给 effectively final 的变量
            final String finalPath = newPath;

            ServerWebExchange mutated = exchange.mutate()
                    .request(request -> request.path(finalPath))
                    .build();

            return chain.filter(mutated);
        };
    }

    @Override
    public List<String> shortcutFieldOrder() {
        return List.of("prefix", "replacement");
    }

    public static class Config {
        private String prefix = "/api";
        private String replacement = "/";

        public String getPrefix() { return prefix; }
        public void setPrefix(String prefix) { this.prefix = prefix; }
        public String getReplacement() { return replacement; }
        public void setReplacement(String replacement) { this.replacement = replacement; }
    }
}
```

在 YAML 中就可以用快捷写法：

```yaml
filters:
  - StripApiPrefix=/api,/     # 第一个参数 prefix，第二个 replacement
```

#### ⚠️ 命名规则：类名必须以 `GatewayFilterFactory` 结尾

这是本工程启动时踩过的**第一个致命错误**：

```
java.lang.IllegalArgumentException: Unable to find GatewayFilterFactory with name StripApiPrefix
```

根因在 `NameUtils.normalizeFilterFactoryName` 的实现（笔者反编译字节码确认）：

```java
public static String normalizeFilterFactoryName(Class<? extends GatewayFilterFactory> clazz) {
    return removeGarbage(clazz.getSimpleName()
        .replace(GatewayFilterFactory.class.getSimpleName(), ""));  // ← 注意是 replace，不是 removeSuffix
}
```

它是把类名中的 `"GatewayFilterFactory"` **字样整体替换为空串**，
而不是"去掉后缀"。所以：

| 类名 | 归一化结果 | YAML 中可用名 |
|---|---|---|
| `StripApiPrefixGatewayFilterFactory` | `StripApiPrefix` | ✅ `StripApiPrefix` |
| `StripApiPrefixFilterFactory` | `StripApiPrefixFilterFactory` | ❌ 找不到 |

**结论**：自定义过滤器工厂的类名**必须**以 `GatewayFilterFactory` 结尾。

### 5.3 路由级日志过滤器

与 `GlobalFilter` 的区别在于：**只挂在指定路由上**，且可按路由传参。

```java
@Component
public class RequestLogGatewayFilterFactory
        extends AbstractGatewayFilterFactory<RequestLogGatewayFilterFactory.Config> {

    @Override
    public GatewayFilter apply(Config config) {
        return (exchange, chain) -> {
            String path = exchange.getRequest().getURI().getRawPath();
            log.info("[ROUTE-LOG][{}] -> {}", config.getTag(), path);
            exchange.getAttributes().put("gateway.demo.route.tag", config.getTag());
            return chain.filter(exchange);
        };
    }

    @Override
    public List<String> shortcutFieldOrder() {
        return List.of("tag");
    }

    public static class Config {
        private String tag = "DEFAULT";
        public String getTag() { return tag; }
        public void setTag(String tag) { this.tag = tag; }
    }
}
```

用法：`- RequestLog=PUBLIC` / `- RequestLog=ORDER` / `- RequestLog=USER-LB`。

### 5.4 内置过滤器工厂速查

除自定义外，还有一批开箱即用的内置过滤器：

| 名称 | 用途 |
|---|---|
| `RewritePath` | 正则改写路径 |
| `StripPrefix` | 剥离 N 段路径 |
| `PrefixPath` | 添加路径前缀 |
| `SetRequestHeader` / `AddRequestHeader` | 设置/追加请求头 |
| `SetResponseHeader` / `AddResponseHeader` | 设置/追加响应头 |
| `RemoveRequestHeader` / `RemoveResponseHeader` | 删除头 |
| `ModifyRequestBody` / `ModifyResponseBody` | 改写请求体/响应体 |
| `RedirectTo` | 重定向 |
| `Retry` | 重试 |
| `RequestRateLimiter` | 限流 |
| `CircuitBreaker` | 熔断 |
| `RequestSize` / `RequestHeaderSize` | 限制请求大小 |
| `PreserveHostHeader` | 保留客户端 Host 头 |
| `TokenRelay` | OAuth2 Token 透传 |
| `CacheRequestBody` | 缓存请求体（供 ReadBody 使用） |

---

## 六、服务发现与负载均衡

### 6.1 lb:// 协议

当 `uri` 以 `lb://` 开头时，网关不会直接建立连接，而是交给
**Spring Cloud LoadBalancer** 挑选一个健康实例。

```
lb://mock-user-service
   ↓
ReactiveLoadBalancerClientFilter（order = 10150）
   ↓
RoundRobinLoadBalancer 从注册表获取实例列表
   ↓
选定实例 → 改写 GATEWAY_REQUEST_URL_ATTR
   ↓
NettyRoutingFilter 转发
```

### 6.2 零依赖演示：SimpleDiscoveryClient

Spring Cloud LoadBalancer 自带一个 `SimpleDiscoveryClient`，
可以直接用配置声明实例，**不需要 Nacos/Eureka**，非常适合本地开发与教学：

```yaml
spring:
  cloud:
    discovery:
      client:
        simple:
          instances:
            mock-user-service:
              - uri: http://127.0.0.1:9002
              - uri: http://127.0.0.1:9003
```

#### ⚠️ 缩进层级：必须是 `spring.cloud.discovery`

我最初把它写成了 `spring.discovery`（少缩进 2 格），结果是：

```
WARN o.s.c.l.core.RoundRobinLoadBalancer : No servers available for service: mock-user-service
```

所有 `lb://` 请求全部 503。**YAML 的缩进错误不会报错，只会静默失效**——
这是排查此类问题最耗时的环节，务必用 `ConfigurationProperties` 前缀反查确认。

**实测**（两个 mock 实例轮询）：

```
############ 6. 负载均衡 lb:// （两个实例轮询）############
第 1 次 -> "instancePort":"9002"
第 2 次 -> "instancePort":"9003"
第 3 次 -> "instancePort":"9002"
第 4 次 -> "instancePort":"9003"
第 5 次 -> "instancePort":"9002"
第 6 次 -> "instancePort":"9003"
```

生产环境把 `simple` 换成 `nacos`/`eureka`/`consul` 即可，其余配置无需改动。

---

## 七、熔断降级

### 7.1 三个必要条件

要让 `CircuitBreaker` 过滤器正常工作，需要三样东西：

1. **依赖**：`spring-cloud-starter-circuitbreaker-resilience4j`
2. **响应式适配层**：`resilience4j-reactor`（**必须显式引入**）
3. **配置**：熔断器实例 + `statusCodes` + `fallbackUri`

![熔断器状态机](images/04-circuit-breaker.png)

### 7.2 statusCodes：5xx 默认不算失败

这是熔断最容易失效的地方。Spring Cloud Gateway 的 `CircuitBreaker` 过滤器
**默认把 5xx 响应视为正常返回**，只有**连接异常、超时**才会被计入失败率。

笔者最初没配 `statusCodes`，实测结果是连续 12 次 500 全部原样返回：

```
--- 8a 连续触发 500，观察熔断器打开后走 fallback ---
500 500 500 500 500 500 500 500 500 500 500 500
```

查 actuator 指标发现熔断器根本没打开：

```json
{"name":"resilience4j.circuitbreaker.state", ... "values":["closed","open",...]}
{"name":"resilience4j.circuitbreaker.not.permitted.calls",
 "measurements":[{"statistic":"COUNT","value":0.0}]}   ← 从未短路
```

**加上 `statusCodes` 后**：

```yaml
- name: CircuitBreaker
  args:
    name: breakerServiceCB
    fallbackUri: forward:/fallback
    statusCodes:
      - 500
      - "502"
      - "503"
      - "504"
```

**实测**：

```
--- 8a 连续触发 500，观察熔断器打开后走 fallback ---
503 503 503 503 503 503 503 503 503 503 503 503
--- 8b 熔断打开后的响应体（应为 fallback 的 503 JSON）---
HTTP/1.1 503 Service Unavailable
{"code":503,"error":"Service Unavailable",
 "message":"下游服务暂时不可用，已触发熔断降级","path":"/fallback"}
```

### 7.3 fallback 的实现

```java
@RestController
public class FallbackController {

    @RequestMapping("/fallback")
    public Mono<Void> fallback(ServerWebExchange exchange) {
        String originalPath = exchange.getRequest().getURI().getRawPath();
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
```

`fallbackUri` 用的是 **`forward:/fallback`（转发）而非重定向**。
这是因为 `ForwardRoutingFilter`（order = `HIGHEST_PRECEDENCE`）会在所有
`GlobalFilter` 之前执行，把 fallbackUri 解析为本地路由，从而避免降级请求
再次进入转发链路造成死循环。

### 7.4 熔断器参数

```yaml
resilience4j:
  circuitbreaker:
    configs:
      default:
        sliding-window-type: COUNT_BASED
        sliding-window-size: 10
        minimum-number-of-calls: 5
        failure-rate-threshold: 50
        wait-duration-in-open-state: 5s
        permitted-number-of-calls-in-half-open-state: 2
        automatic-transition-from-open-to-half-open-enabled: true
    instances:
      breakerServiceCB:
        base-config: default
```

| 参数 | 含义 | 调优建议 |
|---|---|---|
| `sliding-window-size` | 统计窗口大小 | 10~100 |
| `minimum-number-of-calls` | 窗口内最少样本数 | 小流量场景必须调小，否则永不触发 |
| `failure-rate-threshold` | 失败率阈值(%) | 50 起步 |
| `wait-duration-in-open-state` | OPEN 持续时间 | 略大于下游平均恢复时间 |

---

## 八、限流

### 8.1 令牌桶原理

![令牌桶限流原理](images/05-rate-limit.png)

三个参数：

| 参数 | 含义 |
|---|---|
| `replenish-rate` | 每秒补充的令牌数 = 平均 QPS 上限 |
| `burst-capacity` | 桶容量 = 允许的突发流量上限 |
| `requested-tokens` | 单请求消耗的令牌数 |

### 8.2 Gateway 4.1.9 没有内置内存限流器

这是本工程遇到的**第二个致命启动错误**：

```
java.lang.IllegalArgumentException: Unable to find GatewayFilterFactory with name RequestRateLimiter
```

原因：`requestRateLimiterGatewayFilterFactory` 这个 bean 要求同时注入
`RateLimiter` 与 `KeyResolver` 两个 bean，而 4.1.9 中**只提供了 `RedisRateLimiter`**
（需引入 `spring-boot-starter-data-redis-reactive`），**没有内存版本**。

所以必须自己实现一个 `RateLimiter`。本工程实现了内存令牌桶版本：

```java
public class InMemoryRateLimiter extends AbstractRateLimiter<InMemoryRateLimiter.Config> {

    private final Map<String, TokenBucket> buckets = new ConcurrentHashMap<>();

    public InMemoryRateLimiter(ConfigurationService configurationService,
                                RouteDefinitionLocator routeDefinitionLocator) {
        super(Config.class, "", configurationService);
        this.routeDefinitionLocator = routeDefinitionLocator;
    }

    @Override
    public Mono<Response> isAllowed(String id, String requestId) {
        // id 是路由 ID，requestId 是限流键（由 KeyResolver 解析）
        Config effective = resolveConfig(id);
        TokenBucket bucket = buckets.computeIfAbsent(requestId, k -> new TokenBucket(effective));
        bucket.update(effective);

        boolean allowed = bucket.tryAcquire(effective.getRequestedTokens());
        // ... 组装 X-RateLimit-* 响应头
        return Mono.just(new Response(allowed, headers));
    }

    private static final class TokenBucket {
        private double tokens;
        private long lastRefillNanos;

        synchronized void update(Config config) {
            long elapsed = System.nanoTime() - lastRefillNanos;
            if (elapsed <= 0) return;
            double replenished = (elapsed / 1_000_000_000.0) * config.getReplenishRate();
            tokens = Math.min(config.getBurstCapacity(), tokens + replenished);
            lastRefillNanos = System.nanoTime();
        }

        synchronized boolean tryAcquire(int requestedTokens) {
            if (tokens >= requestedTokens) {
                tokens -= requestedTokens;
                return true;
            }
            return false;
        }
    }
}
```

### 8.3 两个隐蔽的坑

#### 坑 1：`isAllowed` 的参数顺序

反编译字节码确认，4.1.9 中调用的是：

```java
rateLimiter.isAllowed(routeId, limitKey)   // 第一个是路由 ID！
```

我最初按 `isAllowed(limitKey, routeId)` 写，导致查配置永远查不到。
加日志后打印出来才看明白：

```
isAllowed id(limitKey)=product-service, requestId(routeId)=ip:127.0.0.1
```

——注意实际是 `id` 存路由 ID、`requestId` 存限流键，命名极具误导性。

#### 坑 2：路由级参数可能静默失效

`AbstractRateLimiter` 依赖 `FilterArgsEvent` 事件接收路由上的限流参数，
而该事件由 `RouteDefinitionRouteLocator` **在加载路由时**发布。
自定义 `RateLimiter` Bean 很可能在此之后才创建，**事件就丢了**。

表现极具迷惑性：限流"能跑"，但一直用默认值 1：

```
X-RateLimit-Burst-Capacity: 1     ← 配置里写的是 10！
X-RateLimit-Replenish-Rate: 1     ← 配置里写的是 10！
```

由于 `AbstractRateLimiter` 的 `hasRelevantKey` 要求 args 的 key
以 `configurationPropertyName` **开头**，而 `RedisRateLimiter` 用的是
`"redis-rate-limiter"`，所以 Redis 版本的 YAML 必须写成：

```yaml
args:
  redis-rate-limiter.replenish-rate: 10    # 注意这个前缀！
  redis-rate-limiter.burst-capacity: 10
```

本工程采用**双通道**方案彻底规避问题：继承父类接收事件的同时，
在 Bean 初始化阶段（`@PostConstruct`，主线程）直接从 `RouteDefinitionLocator`
拉取路由定义自行解析。

> ⚠️ **注意：兜底加载绝不能放在请求线程里做。**
> `isAllowed` 运行在 Reactor 的 event-loop 线程（`reactor-http-epoll-N`）上，
> 该线程禁止阻塞操作，调用 `block()` 会抛：
> `blocking, which is not supported in thread reactor-http-epoll-N`

### 8.4 KeyResolver：限流维度由你决定

```java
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
```

**实测**（同一个用户连续 15 次，不同用户各 1 次）：

```
--- 连续请求 15 次（同一用户，共享同一个令牌桶），观察 429 ---
200 200 200 200 200 200 200 200 200 200 200 200 429 429 429
--- 不同用户互不影响（每个用户独立令牌桶）---
user-A: 200
user-B: 200
--- 限流响应头 ---
HTTP/1.1 200 OK
X-RateLimit-Remaining-Tokens: 9
X-RateLimit-Requested-Tokens: 1
X-RateLimit-Burst-Capacity: 10
X-RateLimit-Replenish-Rate: 10
```

> 📌 **单实例 vs 多实例**：本实现是**单实例**限流。多实例部署时每个实例各算各的，
> 总配额会被放大 N 倍。生产环境需要全局精确限流时，
> 应改用内置的 `RedisRateLimiter`（Redis + Lua 脚本保证原子性）。

---

## 九、动态路由与热更新

### 9.1 痛点

静态路由改一条就要重启网关，多实例部署下还要滚动重启。

### 9.2 实现 RouteDefinitionRepository

```java
@Service
public class DynamicRouteDefinitionRepository implements RouteDefinitionRepository {

    private final Map<String, RouteDefinition> routes = new ConcurrentHashMap<>();
    private final ApplicationEventPublisher publisher;

    @Override
    public Mono<Void> save(Mono<RouteDefinition> route) {
        return route.flatMap(definition -> {
            routes.put(definition.getId(), definition);
            // 发布刷新事件，CachingRouteLocator 会重新加载所有路由
            publisher.publishEvent(new RefreshRoutesEvent(this));
            return Mono.empty();       // 注意：RouteDefinitionWriter#save 返回 Mono<Void>
        });
    }

    @Override
    public Mono<Void> delete(Mono<String> routeId) {
        return routeId.flatMap(id -> {
            routes.remove(id);
            publisher.publishEvent(new RefreshRoutesEvent(this));
            return Mono.empty();
        });
    }

    @Override
    public Flux<RouteDefinition> getRouteDefinitions() {
        return Flux.fromIterable(new ArrayList<>(routes.values()));
    }
}
```

> ⚠️ **接口契约注意**：`RouteDefinitionWriter#save` 与 `#delete` 的返回类型
> 都是 `Mono<Void>`，只表示"写入动作已完成"，**不返回被写入的对象**。
> 我最初写成了 `Mono<RouteDefinition>`，编译报错：
> `return type reactor.core.publisher.Mono<RouteDefinition> is not compatible with Mono<Void>`

### 9.3 管理接口与实测

```java
@RestController
@RequestMapping("/admin")
public class DynamicRouteController {

    @PostMapping("/routes")
    public Mono<ResponseEntity<Map<String, Object>>> save(@RequestBody RouteDefinition definition) {
        return repository.save(Mono.just(definition))
                .then(Mono.fromSupplier(() -> {
                    Map<String, Object> result = new LinkedHashMap<>();
                    result.put("message", "路由已保存并生效");
                    result.put("routeId", definition.getId());
                    return ResponseEntity.status(HttpStatus.CREATED).body(result);
                }));
    }
}
```

**实测**（新增 → 立即访问 → 删除 → 再访问）：

```
--- 10a 新增一条动态路由 ---
{"message":"路由已保存并生效","routeId":"dynamic-demo","uri":"http://127.0.0.1:9001"}
--- 10b 立即访问新路由（应命中，说明热更新生效）---
HTTP/1.1 401 Unauthorized      ← 被鉴权拦截，说明路由确实匹配上了（而非 404）
--- 10c 删除动态路由 ---
{"message":"路由已删除","routeId":"dynamic-demo"}
--- 10d 删除后再访问（应 404）---
http_code=404
```

> 📌 生产环境务必给 `/admin/**` 加独立鉴权与审计，**绝不能暴露到公网**。
> 本工程为演示方便才将其列入 `permit-paths`。

### 9.4 查看路由：Actuator

```yaml
management:
  endpoints:
    web:
      exposure:
        include: health,info,gateway,metrics,refresh
  endpoint:
    gateway:
      enabled: true
```

```bash
curl http://127.0.0.1:18080/actuator/gateway/routes
```

**实测输出**（节选）：

```json
[{"predicate":"(Paths: [/java-dsl/**], match trailing slash: true && Header: X-Env regexp=dev)",
  "route_id":"java-dsl-route",
  "filters":["[...StripApiPrefixGatewayFilterFactory$$Lambda..., order = 0]",
             "[...RequestLogGatewayFilterFactory$$Lambda..., order = 0]"],
  "uri":"http://127.0.0.1:9001/api","order":-10},
 {"predicate":"Paths: [/api/order/**], match trailing slash: true",
  "route_id":"order-service",
  "filters":["[...StripApiPrefix..., order = 1]",
             "[...RequestLog..., order = 2]",
             "[[SpringCloudCircuitBreakerResilience4JFilterFactory name = 'orderServiceCB', fallback = forward:/fallback], order = 3]"],
  "uri":"http://127.0.0.1:9001","order":0}]
```

这个端点在排查"为什么没走我预期的路由"时非常有用。

---

## 十、生产级调优清单

### 10.1 HTTP 客户端（下游连接）

```yaml
spring:
  cloud:
    gateway:
      httpclient:
        connect-timeout: 3000        # TCP 建连超时（毫秒）
        response-timeout: 5s         # 等待下游响应的超时（Duration）
        pool:
          type: elastic              # elastic | fixed
          max-connections: 500
          acquire-timeout: 45000     # 从池中取连接的超时（-1 表示无限等待）
```

**实测超时行为**（下游延迟 10s，网关 `response-timeout: 5s`）：

```
http_code=504 time_total=5.020158s
```

> ⚠️ **`response-timeout` 默认是 `null`（永不超时）**。
> 生产环境不配这个参数，一个卡死的下游就能拖垮整个网关。

### 10.2 调优速查表

| 场景 | 配置 | 说明 |
|---|---|---|
| 下游慢/挂死 | `httpclient.response-timeout` | **必须配**，否则无超时 |
| 建连慢 | `httpclient.connect-timeout` | 建议 3s |
| 高并发 | `httpclient.pool.max-connections` | 按下游承载能力调 |
| 连接池耗尽 | `httpclient.pool.acquire-timeout` | 设为 -1 会无限等待，需谨慎 |
| 响应体过大 | `SetResponseHeader` / 业务侧限制 | 网关不适合做大文件传输 |
| 请求体过大 | `RequestSize` / `RequestHeaderSize` | 防止恶意大包打满内存 |
| 慢调用保护 | `spring.cloud.gateway.httpclient.pool.type=fixed` | 固定池更可控 |
| 优雅停机 | `server.shutdown=graceful` | 等待存量请求完成 |
| 暴露端点 | `management.endpoints.web.exposure.include` | **不要**用 `*` |

### 10.3 JVM 参数建议

```bash
java -XX:+UseG1GC \
     -XX:MaxRAMPercentage=75 \
     -XX:+HeapDumpOnOutOfMemoryError \
     -Xlog:gc*:file=/var/log/gc.log:time,uptime,level,tags \
     -jar gateway-demo.jar
```

响应式网关的堆内存需求通常不大，但**要给连接池留够空间**，
同时避免在 Netty 的 I/O 线程里做阻塞操作。

---

## 十一、踩坑实录

以下是本文所有"坑"的真实报错与根因，全部在验证服务器上复现过。

### 坑 1：`Unable to find GatewayFilterFactory with name StripApiPrefix`

**原因**：自定义过滤器工厂类名不以 `GatewayFilterFactory` 结尾。
`NameUtils` 是用 `replace("GatewayFilterFactory", "")` 整体替换，不是去后缀。

**修复**：类名改为 `StripApiPrefixGatewayFilterFactory`。

### 坑 2：`Unable to find GatewayFilterFactory with name CircuitBreaker`

**原因**：`spring-cloud-starter-circuitbreaker-resilience4j` **不会**传递引入
`resilience4j-reactor`。而 `ReactiveResilience4JAutoConfiguration` 上有
`@ConditionalOnClass(io.github.resilience4j.reactor.circuitbreaker.operator.CircuitBreakerOperator)`，
条件不成立 → `ReactiveCircuitBreakerFactory` 不创建 → 熔断过滤器工厂不注册。

**修复**：显式加依赖。

```xml
<dependency>
    <groupId>io.github.resilience4j</groupId>
    <artifactId>resilience4j-reactor</artifactId>
    <version>${resilience4j.version}</version>
</dependency>
```

### 坑 3：`Unable to find GatewayFilterFactory with name RequestRateLimiter`

**原因**：4.1.9 没有内置内存 `RateLimiter`（只有 `RedisRateLimiter`），
且该过滤器 bean 需要同时注入 `RateLimiter` + `KeyResolver`。

**修复**：自实现 `InMemoryRateLimiter`（见第八节）。

### 坑 4：`No servers available for service: mock-user-service`

**原因**：YAML 缩进错误，`spring.cloud.discovery` 被写成了 `spring.discovery`。

**修复**：确认缩进层级为 4 空格（`spring` → `cloud` → `discovery` → `client` → `simple`）。

### 坑 5：熔断器始终不打开

**原因**：`CircuitBreaker` 默认不把 5xx 视为失败。

**修复**：配置 `statusCodes`。

### 坑 6：限流参数静默失效（用了默认值 1）

**原因**：`FilterArgsEvent` 在路由加载时发布，自定义 `RateLimiter` bean 创建晚于该时机，事件丢失。

**修复**：双通道——继承父类 + `@PostConstruct` 兜底解析路由定义。

### 坑 7：兜底解析时 `block()` 抛异常

```
blocking, which is not supported in thread reactor-http-epoll-3
```

**原因**：`isAllowed` 运行在 event-loop 线程，禁止阻塞。

**修复**：把路由定义加载挪到 `@PostConstruct`（主线程）并用 `subscribe()` 而非 `block()`。

### 坑 8：`/actuator/gateway/routes` 返回 404

**原因**：配置写成了 `management.gateway.enabled`，正确路径是
`management.endpoint.gateway.enabled`。

### 坑 9：`GATEWAY_RESPONSE_STATUS_CODE_ATTR` 常量不存在

**原因**：4.1.9 的 `ServerWebExchangeUtils` 没有这个常量。

**修复**：`exchange.getResponse().getStatusCode()`，返回类型是 `HttpStatusCode` 不是 `HttpStatus`。

### 坑 10：`RouteDefinitionWriter#save` 返回类型不匹配

```
Mono<RouteDefinition> is not compatible with Mono<Void>
```

**修复**：按接口契约返回 `Mono<Void>`，用 `.then(Mono.fromSupplier(...))` 组装响应。

### 坑 11：Java DSL 的 `filters` 找不到 / 返回类型不对

详见 [3.4 节](#34-order-决定匹配优先级) 的对照表。

### 坑 12：lambda 中引用被重新赋值的局部变量

```
local variables referenced from a lambda expression must be final or effectively final
```

**修复**：再赋给一个 effectively final 的变量。

---

## 十二、总结

Spring Cloud Gateway 的核心复杂度不在于"怎么转发请求"，而在于三点：

1. **响应式编程的心智模型**：
   全链路非阻塞，任何 `block()`、JDBC 驱动、同步 HTTP 客户端都会破坏整个模型。
   写自定义过滤器时，`Mono` 的链式写法必须时刻记住"订阅才执行"。

2. **过滤器链的双阶段语义**：
   前置升序、后置逆序。统计耗时、写响应头、清理 MDC 都必须想清楚自己在哪个阶段。

3. **配置的强绑定性**：
   很多配置项（过滤器工厂、限流器、熔断器）依赖特定的 Bean 名称与前缀，
   缺失时不是报错而是**静默降级**。排查"配置不生效"时，
   直接用 `javap` 看字节码、`/actuator/gateway/routes` 看实际生效的过滤器链，
   是最可靠的办法。

---

## 附录：工程结构与运行方式

```
java-demo-spring-cloud-gateway/
├── pom.xml                        # 父 POM：Boot 3.2.12 / Cloud 2023.0.6 / JDK 21
├── gateway-demo/                  # 网关应用
│   ├── config/
│   │   ├── GatewayDemoProperties.java      # 类型安全配置绑定
│   │   ├── GatewayJavaRouteConfig.java     # Java DSL 路由
│   │   ├── RateLimitConfig.java            # KeyResolver 注册
│   │   └── InMemoryRateLimiter.java        # 自实现内存令牌桶
│   ├── filter/
│   │   ├── AuthGlobalFilter.java           # 全局鉴权
│   │   ├── AccessLogGlobalFilter.java      # 全局访问日志 + 耗时
│   │   └── factory/
│   │       ├── StripApiPrefixGatewayFilterFactory.java
│   │       └── RequestLogGatewayFilterFactory.java
│   ├── handler/FallbackController.java     # 熔断降级
│   ├── service/DynamicRouteDefinitionRepository.java  # 动态路由
│   ├── controller/DynamicRouteController.java
│   └── resources/application.yml
├── mock-service/                  # 模拟下游服务
├── scripts/
│   ├── start-all.sh                # 一键启动 4 个进程
│   ├── verify.sh                   # 11 项能力验证
│   └── gen_images.py               # 配图生成脚本
├── images/                         # 博客配图（PNG）
└── docs/
    ├── verify-output.txt           # 验证实测输出
    └── gateway.log                 # 真实运行日志
```

### 构建与运行

```bash
# 构建
mvn clean package -DskipTests

# 启动（网关 18080 + 三个 mock 实例 9001/9002/9003）
bash scripts/start-all.sh

# 验证（11 项能力）
bash scripts/verify.sh
```

### 端口说明

| 端口 | 进程 | 说明 |
|---|---|---|
| 18080 | gateway-demo | 网关 |
| 9001 | mock-service | 默认后端 |
| 9002 | mock-service | 负载均衡实例 1 |
| 9003 | mock-service | 负载均衡实例 2 |

> 网关默认端口用 18080 而非 8080，是因为验证服务器上 8080 已被其他服务占用
> （`nettool-server`），这一点本身也是部署时的常见提醒：**网关端口要提前规划，避免冲突**。

### 验证环境

```
OS        : Kylin Linux Advanced Server V10 (Lance), x86_64, kernel 4.19.90
JDK       : OpenJDK 21.0.2 (Temurin)
Maven     : Apache Maven 3.9.9
Spring Boot           : 3.2.12
Spring Cloud          : 2023.0.6
Spring Cloud Gateway  : 4.1.9
Spring WebFlux        : 6.1.15
Project Reactor       : 3.6.12
Reactor Netty         : 1.1.24
Resilience4j          : 2.2.0
```

---

> 完整源码与验证脚本已推送至：
> **<https://pa.master336.cn:3080/share/java-demo-spring-cloud-gateway.git>**
>
> `git clone https://pa.master336.cn:3080/share/java-demo-spring-cloud-gateway.git`
