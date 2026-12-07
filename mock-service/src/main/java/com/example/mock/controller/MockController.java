package com.example.mock.controller;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 下游业务接口集合。
 *
 * <p>每个接口都为网关的某种能力提供验证入口：正常转发、故障注入（触发熔断）、
 * 慢响应（触发超时）、负载均衡打散等。</p>
 */
@RestController
@RequestMapping
public class MockController {

    private static final Logger log = LoggerFactory.getLogger(MockController.class);

    /**
     * 统计本实例被访问次数，用于验证负载均衡是否生效。
     */
    private final AtomicInteger requestCounter = new AtomicInteger();

    /**
     * 当前实例端口。多实例部署时用它来区分请求被转发到了哪个实例。
     */
    private final String serverPort;

    public MockController(@Value("${server.port:unknown}") String serverPort) {
        this.serverPort = serverPort;
    }

    @GetMapping("/public/hello")
    public Mono<Map<String, Object>> hello() {
        int count = requestCounter.incrementAndGet();
        log.info("mock: /public/hello 被调用，累计 {} 次", count);
        return Mono.just(response("hello from mock-service", count));
    }

    @GetMapping("/order/{id}")
    public Mono<Map<String, Object>> order(@PathVariable("id") String id,
                                           @RequestHeader(value = "X-Gateway-Authenticated", required = false) String authenticated) {
        int count = requestCounter.incrementAndGet();
        log.info("mock: /order/{} 被调用，网关鉴权标记={}", id, authenticated);
        Map<String, Object> body = response("order-" + id, count);
        body.put("gatewayAuthenticated", Boolean.parseBoolean(authenticated));
        return Mono.just(body);
    }

    @PostMapping("/order")
    public Mono<Map<String, Object>> createOrder(@RequestBody Map<String, Object> payload) {
        int count = requestCounter.incrementAndGet();
        log.info("mock: 创建订单 payload={}", payload);
        return Mono.just(response("created", count));
    }

    @GetMapping("/product/list")
    public Mono<Map<String, Object>> productList() {
        int count = requestCounter.incrementAndGet();
        return Mono.just(response("product-list", count));
    }

    /**
     * 故障注入接口：可通过参数控制返回 500。
     *
     * <p>用于验证网关的熔断降级：连续调用若干次后，熔断器打开，
     * 后续请求不再打到下游，而是直接走 fallback。</p>
     */
    @GetMapping("/product/fail")
    public Mono<ResponseEntity<Map<String, Object>>> productFail(
            @RequestParam(value = "status", defaultValue = "500") int status) {
        int count = requestCounter.incrementAndGet();
        log.info("mock: /product/fail 被调用，注入状态码={}", status);
        Map<String, Object> body = response("injected-failure", count);
        body.put("injectedStatus", status);
        return Mono.just(ResponseEntity.status(status).body(body));
    }

    /**
     * 慢响应接口：延迟指定毫秒后返回。
     *
     * <p>用于验证网关的 response-timeout 超时行为，
     * 确认超时后网关返回 504 而不是无限等待。</p>
     */
    @GetMapping("/public/slow")
    public Mono<Map<String, Object>> slow(@RequestParam(value = "ms", defaultValue = "10000") long ms) {
        int count = requestCounter.incrementAndGet();
        log.info("mock: /public/slow 被调用，延迟 {} ms", ms);
        return Mono.delay(Duration.ofMillis(ms))
                .map(tick -> {
                    Map<String, Object> body = response("slow-response", count);
                    body.put("delayMs", ms);
                    return body;
                });
    }

    @GetMapping("/user/profile")
    public Mono<Map<String, Object>> userProfile(
            @RequestHeader(value = "X-User-Id", required = false) String userId) {
        int count = requestCounter.incrementAndGet();
        log.info("mock: /user/profile 被调用, userId={}", userId);
        Map<String, Object> body = response("user-profile", count);
        body.put("userId", userId);
        body.put("instancePort", instancePort());
        return Mono.just(body);
    }

    @GetMapping("/multi/echo")
    public Mono<Map<String, Object>> multi(@RequestHeader(value = "X-Canary", required = false) String canary) {
        int count = requestCounter.incrementAndGet();
        Map<String, Object> body = response("multi-predicate", count);
        body.put("canary", canary);
        return Mono.just(body);
    }

    private Map<String, Object> response(String message, int count) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("message", message);
        body.put("instancePort", instancePort());
        body.put("instanceCount", count);
        body.put("timestamp", System.currentTimeMillis());
        return body;
    }

    private String instancePort() {
        return serverPort;
    }
}
