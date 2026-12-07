#!/bin/bash
# 逐项验证网关能力，每一项都打印实际输出
B=http://127.0.0.1:18080
T="X-Auth-Token: demo-token-2024"

echo "############ 1. 基础路由转发（免鉴权路径）############"
curl -s -i $B/api/public/hello | head -10

echo ""
echo "############ 2. 鉴权拦截（缺少 token 应返回 401）############"
curl -s -i $B/api/order/1001 | head -8

echo ""
echo "############ 3. 鉴权通过（携带正确 token）############"
curl -s -i -H "$T" $B/api/order/1001 | head -10

echo ""
echo "############ 4. Java DSL 路由（需要 X-Env=dev 头）############"
echo "--- 4a 不带 X-Env 头：应匹配不到，返回 404 ---"
curl -s -o /dev/null -w "http_code=%{http_code}\n" $B/java-dsl/public/hello
echo "--- 4b 带 X-Env=dev + token：应命中 Java DSL 路由 ---"
curl -s -i -H "X-Env: dev" -H "$T" $B/java-dsl/public/hello | head -10

echo ""
echo "############ 5. 多断言路由（Path + Method + Header）############"
echo "--- 5a 缺少 X-Canary 头：应 404 ---"
curl -s -o /dev/null -w "http_code=%{http_code}\n" $B/api/multi/echo
echo "--- 5b 带 X-Canary=true 且 GET：应命中 ---"
curl -s -i -H "X-Canary: true" -H "$T" $B/api/multi/echo | head -8
echo "--- 5c 带 X-Canary=true 但 POST：应 404（Method 断言不满足）---"
curl -s -o /dev/null -w "http_code=%{http_code}\n" -X POST -H "X-Canary: true" -H "$T" $B/api/multi/echo

echo ""
echo "############ 6. 负载均衡 lb:// （两个实例轮询）############"
for i in 1 2 3 4 5 6; do
  echo -n "第 $i 次 -> "
  curl -s -H "$T" $B/api/user/profile | grep -o '"instancePort":"[^"]*"'
done

echo ""
echo "############ 7. 限流（RequestRateLimiter：每秒补充 10 个，桶容量 10）############"
echo "--- 连续请求 15 次（同一用户，共享同一个令牌桶），观察 429 ---"
for i in $(seq 1 15); do
  code=$(curl -s -o /dev/null -w "%{http_code}" -H "$T" -H "X-User-Id: rate-fixed-user" $B/api/product/list)
  echo -n "$code "
done
echo ""
echo "--- 不同用户互不影响（每个用户独立令牌桶）---"
echo -n "user-A: "; curl -s -o /dev/null -w "%{http_code}\n" -H "$T" -H "X-User-Id: rate-user-A" $B/api/product/list
echo -n "user-B: "; curl -s -o /dev/null -w "%{http_code}\n" -H "$T" -H "X-User-Id: rate-user-B" $B/api/product/list
echo "--- 限流响应头（应含 X-RateLimit-* 且 burst-capacity=10）---"
curl -s -i -H "$T" -H "X-User-Id: rate-header-demo" $B/api/product/list | head -8

echo ""
echo "############ 8. 熔断降级（CircuitBreaker + fallback）############"
echo "--- 8a 连续触发 500，观察熔断器打开后走 fallback ---"
for i in $(seq 1 12); do
  code=$(curl -s -o /dev/null -w "%{http_code}" -H "$T" $B/api/breaker/product/fail)
  echo -n "$code "
done
echo ""
echo "--- 8b 熔断打开后的响应体（应为 fallback 的 503 JSON）---"
curl -s -i -H "$T" $B/api/breaker/product/fail | head -12

echo ""
echo "############ 9. 超时行为（下游延迟 10s，网关 response-timeout=5s）############"
curl -s -o /dev/null -w "http_code=%{http_code} time_total=%{time_total}s\n" $B/api/public/slow?ms=10000

echo ""
echo "############ 10. 动态路由（新增路由后立即生效，无需重启）############"
echo "--- 10a 新增一条动态路由 ---"
curl -s -X POST http://127.0.0.1:18080/admin/routes \
  -H 'Content-Type: application/json' \
  -d '{"id":"dynamic-demo","uri":"http://127.0.0.1:9001","predicates":[{"name":"Path","args":{"pattern":"/dynamic/**"}}]}' \
  | head -3
echo ""
echo "--- 10b 立即访问新路由（应命中，说明热更新生效）---"
curl -s -i $B/dynamic/public/hello | head -8
echo ""
echo "--- 10c 删除动态路由 ---"
curl -s -X DELETE http://127.0.0.1:18080/admin/routes/dynamic-demo | head -3
echo ""
echo "--- 10d 删除后再访问（应 404）---"
curl -s -o /dev/null -w "http_code=%{http_code}\n" $B/dynamic/public/hello

echo ""
echo "############ 11. Actuator 路由清单 ############"
curl -s http://127.0.0.1:18080/actuator/gateway/routes | head -c 1500
echo ""
