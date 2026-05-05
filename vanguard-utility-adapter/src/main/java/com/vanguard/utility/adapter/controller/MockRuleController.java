package com.vanguard.utility.adapter.controller;

import com.vanguard.utility.adapter.common.ApiResponse;
import com.vanguard.utility.app.infra.mock.db.po.MockRule;
import com.vanguard.utility.app.infra.mock.db.service.MockRuleService;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/mock/rule")
public class MockRuleController {

    private final MockRuleService mockRuleService;

    public MockRuleController(MockRuleService mockRuleService) {
        this.mockRuleService = mockRuleService;
    }

    /**
     * List distinct scenes with rule count.
     */
    @GetMapping("/scenes")
    public ApiResponse<List<Map<String, Object>>> scenes(
            @RequestParam(required = false) String projectId) {
        return ApiResponse.success(mockRuleService.listScenes(projectId));
    }

    /**
     * List rules, optionally filtered by scene/projectId/serviceName/methodName.
     */
    @GetMapping("/list")
    public ApiResponse<List<MockRule>> list(
            @RequestParam(required = false) String scene,
            @RequestParam(required = false) String projectId,
            @RequestParam(required = false) String serviceName,
            @RequestParam(required = false) String methodName) {
        return ApiResponse.success(mockRuleService.list(
                com.baomidou.mybatisplus.core.toolkit.Wrappers.<MockRule>lambdaQuery()
                        .eq(scene != null, MockRule::getScene, scene)
                        .eq(projectId != null, MockRule::getProjectId, projectId)
                        .eq(serviceName != null, MockRule::getServiceName, serviceName)
                        .eq(methodName != null, MockRule::getMethodName, methodName)
                        .orderByDesc(MockRule::getUpdateTime)));
    }

    @GetMapping("/{id}")
    public ApiResponse<MockRule> get(@PathVariable Long id) {
        MockRule rule = mockRuleService.getById(id);
        if (rule == null) {
            return ApiResponse.failure("Rule not found: " + id);
        }
        return ApiResponse.success(rule);
    }

    @PostMapping
    public ApiResponse<MockRule> create(@RequestBody MockRule rule) {
        MockRule existing = mockRuleService.findRule(rule.getScene(), rule.getServiceName(), rule.getMethodName());
        if (existing != null) {
            return ApiResponse.failure("Rule already exists for scene=" + rule.getScene()
                    + ", service=" + rule.getServiceName() + ", method=" + rule.getMethodName());
        }
        mockRuleService.save(rule);
        return ApiResponse.success(rule);
    }

    @PutMapping("/{id}")
    public ApiResponse<MockRule> update(@PathVariable Long id, @RequestBody MockRule rule) {
        MockRule existing = mockRuleService.getById(id);
        if (existing == null) {
            return ApiResponse.failure("Rule not found: " + id);
        }
        rule.setId(id);
        mockRuleService.updateById(rule);
        return ApiResponse.success(rule);
    }

    @PutMapping("/{id}/toggle")
    public ApiResponse<MockRule> toggle(@PathVariable Long id) {
        MockRule existing = mockRuleService.getById(id);
        if (existing == null) {
            return ApiResponse.failure("Rule not found: " + id);
        }
        existing.setEnable(!Boolean.TRUE.equals(existing.getEnable()));
        mockRuleService.updateById(existing);
        return ApiResponse.success(existing);
    }

    @DeleteMapping("/{id}")
    public ApiResponse<String> delete(@PathVariable Long id) {
        mockRuleService.removeById(id);
        return ApiResponse.success("Deleted");
    }
}
