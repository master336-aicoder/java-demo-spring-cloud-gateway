package com.example.mock;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;

/**
 * 模拟下游微服务。
 *
 * <p>端口通过 {@code --server.port} 参数覆盖，可启动多个实例
 * 来演示网关的负载均衡（lb:// 协议）。</p>
 */
@SpringBootApplication(exclude = DataSourceAutoConfiguration.class)
public class MockServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(MockServiceApplication.class, args);
    }
}
