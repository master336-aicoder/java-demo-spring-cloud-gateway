#!/bin/bash
# 启动全部服务：
#   mock-service :9001  (默认后端)
#   mock-service :9002  (负载均衡实例 1)
#   mock-service :9003  (负载均衡实例 2)
#   gateway      :18080
source /opt/env.sh
cd /root/java-demo-spring-cloud-gateway

LOGDIR=/root/gw-logs
mkdir -p $LOGDIR

pkill -f 'mock-service.jar' 2>/dev/null
pkill -f 'gateway-demo.jar' 2>/dev/null
sleep 2

start_mock() {
  local port=$1
  nohup java -jar mock-service/target/mock-service.jar --server.port=$port \
      > $LOGDIR/mock-$port.log 2>&1 &
  echo "started mock on $port, pid=$!"
}

start_mock 9001
start_mock 9002
start_mock 9003

sleep 12

nohup java -jar gateway-demo/target/gateway-demo.jar \
    > $LOGDIR/gateway.log 2>&1 &
echo "started gateway, pid=$!"

sleep 15

echo "=== 端口状态 ==="
ss -lnt | grep -E ':(18080|9001|9002|9003)' || echo "端口未就绪"
echo "=== 健康检查 ==="
for p in 9001 9002 9003; do
  echo -n "mock-$p: "
  curl -s -o /dev/null -w "%{http_code}\n" http://127.0.0.1:$p/public/hello
done
echo -n "gateway-health: "
curl -s -o /dev/null -w "%{http_code}\n" http://127.0.0.1:18080/actuator/health
