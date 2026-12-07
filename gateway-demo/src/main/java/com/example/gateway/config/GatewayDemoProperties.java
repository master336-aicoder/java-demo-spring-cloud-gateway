package com.example.gateway.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 网关自定义配置项。
 *
 * <p>演示"类型安全配置绑定"：把 {@code gateway.demo.*} 下的配置绑定为强类型对象，
 * 而不是散落在代码里读取 Environment。</p>
 */
@Component
@ConfigurationProperties(prefix = "gateway.demo")
public class GatewayDemoProperties {

    /**
     * 需要鉴权的路径前缀白名单之外的请求都必须携带合法 token。
     */
    private String authToken = "demo-token-2024";

    /**
     * 免鉴权路径（Ant 风格）。
     */
    private String[] permitPaths = {"/api/public/**", "/actuator/**"};

    /**
     * 熔断器滑动窗口中允许的最小失败请求数。
     */
    private int circuitBreakerMinimumNumberOfCalls = 5;

    /**
     * 熔断器失败率阈值（百分比）。
     */
    private float circuitBreakerFailureRateThreshold = 50f;

    /**
     * 熔断器从 OPEN 转 HALF_OPEN 的等待时间（秒）。
     */
    private int circuitBreakerWaitDurationInOpenState = 5;

    /**
     * 是否在响应头回写网关处理耗时（毫秒）。
     */
    private boolean exposeLatencyHeader = true;

    public String getAuthToken() {
        return authToken;
    }

    public void setAuthToken(String authToken) {
        this.authToken = authToken;
    }

    public String[] getPermitPaths() {
        return permitPaths;
    }

    public void setPermitPaths(String[] permitPaths) {
        this.permitPaths = permitPaths;
    }

    public int getCircuitBreakerMinimumNumberOfCalls() {
        return circuitBreakerMinimumNumberOfCalls;
    }

    public void setCircuitBreakerMinimumNumberOfCalls(int circuitBreakerMinimumNumberOfCalls) {
        this.circuitBreakerMinimumNumberOfCalls = circuitBreakerMinimumNumberOfCalls;
    }

    public float getCircuitBreakerFailureRateThreshold() {
        return circuitBreakerFailureRateThreshold;
    }

    public void setCircuitBreakerFailureRateThreshold(float circuitBreakerFailureRateThreshold) {
        this.circuitBreakerFailureRateThreshold = circuitBreakerFailureRateThreshold;
    }

    public int getCircuitBreakerWaitDurationInOpenState() {
        return circuitBreakerWaitDurationInOpenState;
    }

    public void setCircuitBreakerWaitDurationInOpenState(int circuitBreakerWaitDurationInOpenState) {
        this.circuitBreakerWaitDurationInOpenState = circuitBreakerWaitDurationInOpenState;
    }

    public boolean isExposeLatencyHeader() {
        return exposeLatencyHeader;
    }

    public void setExposeLatencyHeader(boolean exposeLatencyHeader) {
        this.exposeLatencyHeader = exposeLatencyHeader;
    }
}
