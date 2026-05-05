package com.vanguard.utility.app;

import cn.hutool.http.HttpRequest;
import cn.hutool.http.HttpResponse;
import cn.hutool.json.JSONUtil;
import com.jayway.jsonpath.DocumentContext;
import com.jayway.jsonpath.JsonPath;
import com.vanguard.utility.app.config.MockRuleProperties;
import com.vanguard.utility.app.infra.mock.db.po.MockRule;
import com.vanguard.utility.app.infra.mock.db.service.MockRuleService;
import com.vanguard.utility.client.mock.MockContext;
import com.vanguard.utility.client.mock.MockResult;
import groovy.lang.Binding;
import groovy.lang.GroovyShell;
import org.codehaus.groovy.control.CompilerConfiguration;
import org.codehaus.groovy.control.customizers.SecureASTCustomizer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

@Service
public class MockServiceManager {

    private static final Logger log = LoggerFactory.getLogger(MockServiceManager.class);

    private final MockRuleProperties mockRuleProperties;
    private final MockRuleService mockRuleService;

    public MockServiceManager(MockRuleProperties mockRuleProperties, MockRuleService mockRuleService) {
        this.mockRuleProperties = mockRuleProperties;
        this.mockRuleService = mockRuleService;
    }

    public MockResult forwardContext(MockContext context) {
        // 1. Try local DB first
        MockResult result = queryLocalRule(context);
        if (result != null) {
            return result;
        }

        // 2. Fallback to external mock rule service
        return queryExternalRule(context);
    }

    private static final String DEFAULT_SCENE = "default";

    private MockResult queryLocalRule(MockContext context) {
        try {
            MockRule rule = mockRuleService.findRule(
                    context.getScene(),
                    context.getServiceName(),
                    context.getMethodName());

            if (rule == null) {
                if (!DEFAULT_SCENE.equals(context.getScene())) {
                    rule = mockRuleService.findRule(
                            DEFAULT_SCENE,
                            context.getServiceName(),
                            context.getMethodName());
                }
            }

            if (rule == null) {
                return null;
            }

            MockResult result = new MockResult();
            result.setEnable(Boolean.TRUE.equals(rule.getEnable()));

            if (!result.isEnable()) {
                return result;
            }

            // Set delay info (filter side will handle sleep)
            if (rule.getDelayMs() != null && rule.getDelayMs() > 0) {
                result.setDelayMs(rule.getDelayMs());
            }

            // Set exception info (filter side will throw)
            if (Boolean.TRUE.equals(rule.getThrowException())) {
                result.setExceptionMessage("Mock exception from scene=" + context.getScene()
                        + ", service=" + context.getServiceName() + "#" + context.getMethodName());
                return result;
            }

            // Execute script or return static content
            String content = resolveContent(rule, context);
            result.setContent(content);

            log.debug("Local mock rule hit: scene={}, service={}#{}, enable={}, hasScript={}",
                    context.getScene(), context.getServiceName(), context.getMethodName(),
                    result.isEnable(), rule.getScriptContent() != null);
            return result;
        } catch (Exception e) {
            log.warn("Local mock rule execution failed: {}", e.getMessage(), e);
            return null;
        }
    }

    /**
     * Resolve mock content: script > static response body.
     */
    private String resolveContent(MockRule rule, MockContext context) {
        String script = rule.getScriptContent();
        if (script != null && !script.trim().isEmpty()) {
            return executeScript(script, context);
        }
        return rule.getResponseBody();
    }

    /**
     * Execute Groovy script with context variables injected.
     *
     * Available variables in script:
     *   params      - method arguments Object[]
     *   paramTypes  - parameter type names String[]
     *   scene       - scene name
     *   serviceName - interface name
     *   methodName  - method name
     *
     * Script should return the mock result (will be JSON-serialized).
     */
    private static final CompilerConfiguration GROOVY_CONFIG;

    static {
        SecureASTCustomizer secure = new SecureASTCustomizer();
        secure.setImportsWhitelist(Collections.emptyList());
        secure.setStarImportsWhitelist(Collections.emptyList());
        secure.setStaticImportsWhitelist(Collections.emptyList());
        secure.setStaticStarImportsWhitelist(Collections.emptyList());
        // Block dangerous method calls
        secure.setMethodDefinitionAllowed(false);
        // Only allow expressions and return statements
        secure.setStatementsWhitelist(Arrays.asList(
                org.codehaus.groovy.ast.stmt.ExpressionStatement.class,
                org.codehaus.groovy.ast.stmt.ReturnStatement.class,
                org.codehaus.groovy.ast.stmt.IfStatement.class,
                org.codehaus.groovy.ast.stmt.ForStatement.class,
                org.codehaus.groovy.ast.stmt.WhileStatement.class,
                org.codehaus.groovy.ast.stmt.BlockStatement.class,
                org.codehaus.groovy.ast.stmt.TryCatchStatement.class
        ));
        // Block dangerous receivers (File, Runtime, ProcessBuilder, etc.)
        secure.setReceiversBlackList(Arrays.asList(
                "java.io.File",
                "java.lang.Runtime",
                "java.lang.ProcessBuilder",
                "java.lang.System",
                "java.lang.Thread",
                "java.lang.ClassLoader",
                "java.net.URL",
                "java.lang.Process"
        ));

        GROOVY_CONFIG = new CompilerConfiguration();
        GROOVY_CONFIG.addCompilationCustomizers(secure);
    }

    private String executeScript(String script, MockContext context) {
        Binding binding = new Binding();
        binding.setVariable("params", context.getArguments());
        binding.setVariable("paramTypes", context.getParamTypes());
        binding.setVariable("scene", context.getScene());
        binding.setVariable("serviceName", context.getServiceName());
        binding.setVariable("methodName", context.getMethodName());

        GroovyShell shell = new GroovyShell(binding, GROOVY_CONFIG);
        Object result = shell.evaluate(script);

        if (result == null) {
            return null;
        }
        if (result instanceof String) {
            return (String) result;
        }
        return JSONUtil.toJsonStr(result);
    }

    private MockResult queryExternalRule(MockContext context) {
        MockResult result = new MockResult();
        String mockRuleUrl = mockRuleProperties.getUrl();
        if (mockRuleUrl == null || mockRuleUrl.trim().isEmpty()) {
            return result;
        }

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("scene", context.getScene());
        body.put("rule", context.getServiceName() + "#" + context.getMethodName());
        body.put("param", context.getArguments());
        body.put("features", null);

        try (HttpResponse resp = HttpRequest.post(mockRuleUrl + "/mock/scene/query")
                .body(JSONUtil.toJsonStr(body))
                .timeout(10_000)
                .execute()) {
            if (!resp.isOk()) {
                return result;
            }
            DocumentContext json = JsonPath.parse(resp.body());
            Integer code = json.read("$.code", Integer.class);
            if (code == null || code != 200) {
                return result;
            }
            Boolean enabled = json.read("$.data.enable", Boolean.class);
            if (Boolean.TRUE.equals(enabled)) {
                result.setEnable(true);
                Object content = json.read("$.data.content");
                result.setContent(content == null ? null : JSONUtil.toJsonStr(content));
            }
            return result;
        } catch (Exception e) {
            log.warn("External mock rule request failed: {}", e.getMessage());
            return result;
        }
    }
}
