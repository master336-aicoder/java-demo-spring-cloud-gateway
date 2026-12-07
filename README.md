# java-demo-spring-cloud-gateway

Spring Cloud Gateway 深度实践工程：完整可运行示例 + 深度技术博客。

配套博客：**[docs/spring-cloud-gateway-guide.md](docs/spring-cloud-gateway-guide.md)**

---

## 一、工程简介

本工程是一个**零外部依赖**（不需要 Nacos / Eureka / Redis）的 Spring Cloud Gateway 演示项目，
所有网关能力——路由转发、断言匹配、全局鉴权、访问日志、负载均衡、限流、熔断降级、
动态路由热更新——都在本仓库内跑通，并在验证服务器上逐项实测。

### 技术栈

| 组件 | 版本 |
|---|---|
| JDK | 21.0.2 |
| Spring Boot | 3.2.12 |
| Spring Cloud | 2023.0.6 |
| Spring Cloud Gateway | 4.1.9 |
| Spring WebFlux | 6.1.15 |
| Project Reactor | 3.6.12 |
| Reactor Netty | 1.1.24 |
| Resilience4j | 2.2.0 |

### 验证环境

```
OS   : Kylin Linux Advanced Server V10 (Lance), x86_64, kernel 4.19.90
JDK  : OpenJDK 21.0.2
Maven: Apache Maven 3.9.9
```

---

## 二、快速开始

```bash
# 1. 构建
mvn clean package -DskipTests

# 2. 启动（网关 18080 + mock 实例 9001/9002/9003）
bash scripts/start-all.sh

# 3. 验证（11 项能力，输出真实结果）
bash scripts/verify.sh

# 4. 查看路由清单
curl http://127.0.0.1:18080/actuator/gateway/routes
```

### 端口规划

| 端口 | 进程 | 说明 |
|---|---|---|
| 18080 | gateway-demo | 网关入口 |
| 9001 | mock-service | 默认后端服务 |
| 9002 | mock-service | 负载均衡实例 1 |
| 9003 | mock-service | 负载均衡实例 2 |

> 网关用 18080 而非默认 8080，是为了避开验证服务器上已被占用的端口。

---

## 三、目录结构

```
java-demo-spring-cloud-gateway/
├── pom.xml                              父 POM（依赖与版本统一管理）
├── gateway-demo/                        网关应用
│   ├── src/main/java/com/example/gateway/
│   │   ├── GatewayApplication.java
│   │   ├── config/
│   │   │   ├── GatewayDemoProperties.java        类型安全的配置绑定
│   │   │   ├── GatewayJavaRouteConfig.java       Java DSL 路由定义
│   │   │   ├── RateLimitConfig.java              KeyResolver 注册
│   │   │   └── InMemoryRateLimiter.java          自实现内存令牌桶限流器
│   │   ├── filter/
│   │   │   ├── AuthGlobalFilter.java             全局鉴权过滤器
│   │   │   ├── AccessLogGlobalFilter.java        全局访问日志 + 耗时统计
│   │   │   └── factory/
│   │   │       ├── StripApiPrefixGatewayFilterFactory.java
│   │   │       └── RequestLogGatewayFilterFactory.java
│   │   ├── handler/FallbackController.java       熔断降级处理器
│   │   ├── service/DynamicRouteDefinitionRepository.java  动态路由仓储
│   │   └── controller/DynamicRouteController.java
│   └── src/main/resources/application.yml
├── mock-service/                        模拟下游微服务（含故障注入与慢响应）
├── scripts/
│   ├── start-all.sh                     一键启动脚本
│   ├── verify.sh                        11 项能力验证脚本
│   └── gen_images.py                    博客配图生成脚本（matplotlib）
├── images/                              博客配图（PNG，6 张）
└── docs/
    ├── spring-cloud-gateway-guide.md    深度技术博客
    ├── verify-output.txt                验证实测输出
    └── gateway.log                      真实运行日志
```

---

## 四、演示的能力清单

`scripts/verify.sh` 覆盖以下 11 项能力，全部为服务器实测结果（见 `docs/verify-output.txt`）：

| # | 能力 | 验证方式 | 实测结果 |
|---|---|---|---|
| 1 | 基础路由转发 | `GET /api/public/hello` | 200，带 `X-Response-Time-Ms` |
| 2 | 全局鉴权拦截 | 缺 token 请求 | 401 + JSON 错误体 |
| 3 | 鉴权通过 + 身份透传 | 带 token 请求 | 200，下游收到 `X-Gateway-Authenticated` |
| 4 | Java DSL 路由 | `X-Env: dev` 头 | 无头 404，有头 200 |
| 5 | 多断言组合 | Path + Method + Header | 缺头 404，方法不符 405 |
| 6 | `lb://` 负载均衡 | 连续 6 次请求 | 9002/9003 轮询 |
| 7 | 限流 | 同用户 15 次 + 异用户各 1 次 | 12 次 200 后 429，用户间隔离 |
| 8 | 熔断降级 | 连续 12 次 5xx | 全部 503 fallback JSON |
| 9 | 超时 | 下游延迟 10s | 504，耗时 5.02s |
| 10 | 动态路由热更新 | 增删路由 | 立即生效，删除后 404 |
| 11 | Actuator 路由清单 | `/actuator/gateway/routes` | 返回完整路由与过滤器链 |

---

## 五、博客要点速览

博客覆盖以下主题，每一条都附带真实报错与实测输出：

- **响应式原理**：为什么网关必须用 WebFlux 而非 Servlet，阻塞模型与响应式模型的吞吐差异
- **请求六阶段**：路由缓存 → 断言匹配 → 过滤器链构建 → 地址改写 → 链执行 → 转发
- **过滤器链双阶段语义**：前置升序、后置逆序（与 Servlet 相反的直觉）
- **Java DSL 的类型约束**：`filters` 必须在 `uri` 之前、`build()` 不能链在 `filters` 外
- **过滤器工厂命名规则**：类名必须以 `GatewayFilterFactory` 结尾
- **熔断 statusCodes**：5xx 默认不算失败，不配置则熔断永不触发
- **限流参数静默失效**：`FilterArgsEvent` 时序问题与双通道解决方案
- **YAML 缩进陷阱**：`spring.cloud.discovery` 写错层级只静默失效不报错
- **响应式线程约束**：event-loop 线程禁止 `block()`
- **生产调优清单**：连接池、超时、JVM 参数、优雅停机

---

## 六、提交记录

```bash
git log --oneline
git remote -v
```
