package com.vanguard.utility.app.infra.mock.db.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.vanguard.utility.app.infra.mock.db.mapper.MockRuleMapper;
import com.vanguard.utility.app.infra.mock.db.po.MockRule;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Service
public class MockRuleService extends ServiceImpl<MockRuleMapper, MockRule> {

    public MockRule findRule(String scene, String serviceName, String methodName) {
        return getOne(Wrappers.<MockRule>lambdaQuery()
                .eq(MockRule::getScene, scene)
                .eq(MockRule::getServiceName, serviceName)
                .eq(MockRule::getMethodName, methodName)
                .last("LIMIT 1"));
    }

    public MockRule findByScene(String scene) {
        return getOne(Wrappers.<MockRule>lambdaQuery()
                .eq(MockRule::getScene, scene)
                .eq(MockRule::getEnable, true)
                .last("LIMIT 1"));
    }

    /**
     * List distinct scenes with rule count, optionally filtered by projectId.
     * Returns: [{scene, count}, ...]
     */
    public List<Map<String, Object>> listScenes(String projectId) {
        List<MockRule> rules = list(Wrappers.<MockRule>lambdaQuery()
                .eq(projectId != null, MockRule::getProjectId, projectId)
                .select(MockRule::getScene, MockRule::getProjectId)
                .orderByDesc(MockRule::getUpdateTime));

        return rules.stream()
                .collect(Collectors.groupingBy(MockRule::getScene, LinkedHashMap::new, Collectors.counting()))
                .entrySet().stream()
                .map(e -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("scene", e.getKey());
                    m.put("count", e.getValue());
                    return m;
                })
                .collect(Collectors.toList());
    }
}
