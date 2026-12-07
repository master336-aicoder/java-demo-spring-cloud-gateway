package com.example.gateway.controller;

import com.example.gateway.service.DynamicRouteDefinitionRepository;
import org.springframework.cloud.gateway.route.RouteDefinition;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 动态路由管理接口（演示用）。
 *
 * <p>暴露以下能力：</p>
 * <ul>
 *   <li>{@code GET    /admin/routes}：查看当前动态路由；</li>
 *   <li>{@code POST   /admin/routes}：新增/覆盖一条动态路由（立即生效，无需重启）；</li>
 *   <li>{@code DELETE /admin/routes/{id}}：删除动态路由；</li>
 *   <li>{@code POST   /admin/routes/refresh}：手动触发路由缓存刷新。</li>
 * </ul>
 *
 * <p>生产环境务必为这些接口加上独立的鉴权与审计，且不要暴露到公网。</p>
 */
@RestController
@RequestMapping("/admin")
public class DynamicRouteController {

    private final DynamicRouteDefinitionRepository repository;

    public DynamicRouteController(DynamicRouteDefinitionRepository repository) {
        this.repository = repository;
    }

    @GetMapping("/routes")
    public Mono<Map<String, Object>> list() {
        return repository.getRouteDefinitions()
                .collectList()
                .map(definitions -> {
                    Map<String, Object> result = new LinkedHashMap<>();
                    result.put("count", definitions.size());
                    result.put("routes", definitions);
                    return result;
                });
    }

    @PostMapping("/routes")
    public Mono<ResponseEntity<Map<String, Object>>> save(@RequestBody RouteDefinition definition) {
        // 注意：save 的返回类型是 Mono<Void>，这里用 then + 自行组装响应
        return repository.save(Mono.just(definition))
                .then(Mono.fromSupplier(() -> {
                    Map<String, Object> result = new LinkedHashMap<>();
                    result.put("message", "路由已保存并生效");
                    result.put("routeId", definition.getId());
                    result.put("uri", String.valueOf(definition.getUri()));
                    return ResponseEntity.status(HttpStatus.CREATED).body(result);
                }));
    }

    @DeleteMapping("/routes/{id}")
    public Mono<ResponseEntity<Map<String, Object>>> delete(@PathVariable("id") String id) {
        if (!repository.exists(id)) {
            return Mono.just(ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(Map.of("message", "路由不存在", "routeId", id)));
        }
        return repository.delete(Mono.just(id))
                .then(Mono.fromSupplier(() -> {
                    Map<String, Object> result = new LinkedHashMap<>();
                    result.put("message", "路由已删除");
                    result.put("routeId", id);
                    return ResponseEntity.ok(result);
                }));
    }

    @PostMapping("/routes/refresh")
    public Map<String, Object> refresh() {
        repository.refresh();
        return Map.of("message", "已触发路由刷新");
    }
}
