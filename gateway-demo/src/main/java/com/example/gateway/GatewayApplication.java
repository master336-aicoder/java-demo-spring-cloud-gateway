package com.example.gateway;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.client.discovery.EnableDiscoveryClient;

/**
 * Spring Cloud Gateway 启动类。
 *
 * <p>关键点：Spring Cloud Gateway 运行在 Spring WebFlux（Reactor Netty）之上，
 * 全链路非阻塞，因此本工程不能引入 spring-boot-starter-web（Servlet 栈），
 * 否则会触发 MvcFoundOnClasspathException / 启动失败。</p>
 */
@SpringBootApplication
@EnableDiscoveryClient
public class GatewayApplication {

    public static void main(String[] args) {
        SpringApplication.run(GatewayApplication.class, args);
    }
}
