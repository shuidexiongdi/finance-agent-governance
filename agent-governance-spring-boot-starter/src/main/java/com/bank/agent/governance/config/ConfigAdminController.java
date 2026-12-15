package com.bank.agent.governance.config;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * 配置治理管理端。生产必须置于独立管理端口 + 行内 RBAC 之后，禁止对客暴露。
 * 每次发布/回滚都会产生新版本号，可直接作为变更审计凭据。
 */
@RestController
@RequestMapping("/agent/governance/config")
public class ConfigAdminController {

    private final ConfigVersionRegistry registry;

    public ConfigAdminController(ConfigVersionRegistry registry) {
        this.registry = registry;
    }

    @GetMapping("/current")
    public Map<String, Object> current() {
        ConfigVersionRegistry.ConfigSnapshot snapshot = registry.current();
        return Map.of(
                "version", snapshot.version(),
                "keys", snapshot.entries().keySet(),
                "grayTenants", snapshot.grayTenants(),
                "updatedAt", snapshot.updatedAt().toString());
    }

    @PostMapping("/publish")
    public ResponseEntity<?> publish(@RequestBody PublishRequest request) {
        if (request.entries() == null || request.entries().isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of("error", "entries is empty"));
        }
        ConfigVersionRegistry.ConfigSnapshot snapshot =
                registry.publish(request.entries(), request.grayTenants());
        return ResponseEntity.ok(Map.of("version", snapshot.version()));
    }

    @PostMapping("/rollback")
    public ResponseEntity<?> rollback() {
        try {
            ConfigVersionRegistry.ConfigSnapshot snapshot = registry.rollback();
            return ResponseEntity.ok(Map.of("version", snapshot.version()));
        } catch (IllegalStateException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    public record PublishRequest(Map<String, String> entries, List<String> grayTenants) {}
}
