package com.vanguard.utility.adapter.controller;

import com.vanguard.utility.adapter.common.ApiResponse;
import com.vanguard.utility.adapter.vo.rpc.GenericInvokeRequest;
import com.vanguard.utility.app.GenericInvokeManager;
import com.vanguard.utility.app.infra.rpc.DubboGenericInvokeFactory;
import com.vanguard.utility.app.model.ApplicationTree;
import com.vanguard.utility.app.model.GenericInvokeParam;
import com.vanguard.utility.app.model.RpcDubboRequest;
import com.vanguard.utility.app.service.NacosMetadataService;
import com.vanguard.utility.app.service.RpcInvokeService;
import com.vanguard.utility.app.utils.DubboParameterExampleGenerator;
import org.apache.commons.lang3.StringUtils;
import org.apache.dubbo.rpc.RpcContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import javax.validation.Valid;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

@RestController
@Validated
@RequestMapping("/rpc")
public class RpcController {

    private static final Logger logger = LoggerFactory.getLogger(RpcController.class);

    private final GenericInvokeManager genericInvokeManager;
    private final DubboGenericInvokeFactory dubboGenericInvokeFactory;
    private final RpcInvokeService rpcInvokeService;
    private final NacosMetadataService nacosMetadataService;
    private final DubboParameterExampleGenerator parameterExampleGenerator;

    private static final int MAX_CONCURRENT_REQUESTS = 1000;
    private static final int MAX_REQUESTS_PER_SECOND = 100;
    private final AtomicInteger concurrentRequests = new AtomicInteger(0);
    private final AtomicLong lastSecond = new AtomicLong(0);
    private final AtomicInteger requestsThisSecond = new AtomicInteger(0);

    public RpcController(GenericInvokeManager genericInvokeManager,
                         DubboGenericInvokeFactory dubboGenericInvokeFactory,
                         RpcInvokeService rpcInvokeService,
                         NacosMetadataService nacosMetadataService,
                         DubboParameterExampleGenerator parameterExampleGenerator) {
        this.genericInvokeManager = genericInvokeManager;
        this.dubboGenericInvokeFactory = dubboGenericInvokeFactory;
        this.rpcInvokeService = rpcInvokeService;
        this.nacosMetadataService = nacosMetadataService;
        this.parameterExampleGenerator = parameterExampleGenerator;
    }

    // ==================== Legacy endpoint (backward compatible) ====================

    @PostMapping("/generic/invoke")
    public ApiResponse<Object> genericInvoke(@Valid @RequestBody GenericInvokeRequest request) {
        GenericInvokeParam param = new GenericInvokeParam();
        param.setService(request.getService());
        param.setMethod(request.getMethod());
        param.setParameterTypes(request.getParameterTypes());
        param.setArguments(request.getArguments());
        param.setGroup(request.getGroup());
        param.setVersion(request.getVersion());
        param.setUrl(request.getUrl());
        param.setTimeoutMs(request.getTimeoutMs());
        try {
            return ApiResponse.success(genericInvokeManager.invoke(param));
        } catch (Exception e) {
            return ApiResponse.failure(e.getMessage());
        }
    }

    // ==================== Enhanced RPC invocation endpoints ====================

    @PostMapping("/invoke")
    public ApiResponse<Object> invokeRpc(@RequestBody RpcDubboRequest request) {
        if (!checkRateLimit()) {
            return ApiResponse.failure("Request too frequent");
        }
        if (StringUtils.isNotBlank(request.getDubboTag())) {
            RpcContext.getClientAttachment().setAttachment("dubbo.tag", request.getDubboTag());
        }
        try {
            Object result = rpcInvokeService.invokeRpc(request);
            return ApiResponse.success(result);
        } catch (Exception e) {
            logger.error("RPC call failed: {}", e.getMessage(), e);
            return ApiResponse.failure("RPC invoke failed: " + e.getMessage());
        } finally {
            concurrentRequests.decrementAndGet();
        }
    }

    @PostMapping("/invoke-async")
    public CompletableFuture<ApiResponse<Object>> invokeRpcAsync(@RequestBody RpcDubboRequest request) {
        if (!checkRateLimit()) {
            return CompletableFuture.completedFuture(ApiResponse.failure("Request too frequent"));
        }
        if (StringUtils.isNotBlank(request.getDubboTag())) {
            RpcContext.getClientAttachment().setAttachment("dubbo.tag", request.getDubboTag());
        }
        try {
            return rpcInvokeService.invokeRpcAsync(request)
                    .thenApply(ApiResponse::success)
                    .exceptionally(throwable -> ApiResponse.failure("Async RPC failed: " + throwable.getMessage()))
                    .whenComplete((result, throwable) -> concurrentRequests.decrementAndGet());
        } catch (Exception e) {
            concurrentRequests.decrementAndGet();
            return CompletableFuture.completedFuture(ApiResponse.failure("Async RPC setup failed: " + e.getMessage()));
        }
    }

    @PostMapping("/batch-invoke")
    public ApiResponse<Object> batchInvokeRpc(@RequestBody List<RpcDubboRequest> requests) {
        if (!checkRateLimit()) {
            return ApiResponse.failure("Request too frequent");
        }
        try {
            List<Object> results = new ArrayList<>();
            for (RpcDubboRequest request : requests) {
                if (StringUtils.isNotBlank(request.getDubboTag())) {
                    RpcContext.getClientAttachment().setAttachment("dubbo.tag", request.getDubboTag());
                }
                try {
                    results.add(rpcInvokeService.invokeRpc(request));
                } catch (Exception e) {
                    results.add("Failed: " + e.getMessage());
                }
            }
            return ApiResponse.success(results);
        } catch (Exception e) {
            return ApiResponse.failure("Batch RPC failed: " + e.getMessage());
        } finally {
            concurrentRequests.decrementAndGet();
        }
    }

    // ==================== Schema & Metadata endpoints ====================

    @GetMapping("/schema")
    public ApiResponse<Map<String, Object>> getSchema(
            @RequestParam String interfaceName,
            @RequestParam String application,
            @RequestParam(required = false) String methodName) {
        try {
            Map<String, Object> schema = nacosMetadataService.getServiceMetadata(interfaceName, application);
            if (schema == null) {
                return ApiResponse.failure("Service metadata not found");
            }
            if (StringUtils.isNotBlank(methodName)) {
                Map<String, Object> filtered = filterSchemaByMethod(schema, methodName);
                if (filtered == null || filtered.isEmpty()) {
                    return ApiResponse.failure("Method not found: " + methodName);
                }
                return ApiResponse.success(filtered);
            }
            return ApiResponse.success(schema);
        } catch (Exception e) {
            return ApiResponse.failure("Get schema failed: " + e.getMessage());
        }
    }

    @GetMapping("/methods")
    public ApiResponse<List<String>> getMethods(
            @RequestParam String interfaceName,
            @RequestParam String application) {
        try {
            return ApiResponse.success(nacosMetadataService.getServiceMethods(interfaceName, application));
        } catch (Exception e) {
            return ApiResponse.failure("Get methods failed: " + e.getMessage());
        }
    }

    @GetMapping("/method-params")
    public ApiResponse<Map<String, Object>> getMethodParams(
            @RequestParam String interfaceName,
            @RequestParam String application,
            @RequestParam String methodName) {
        try {
            Map<String, Object> schema = nacosMetadataService.getServiceMetadata(interfaceName, application);
            if (schema == null) {
                return ApiResponse.failure("Service metadata not found");
            }

            @SuppressWarnings("unchecked")
            List<Map<String, Object>> methods = (List<Map<String, Object>>) schema.get("methods");
            if (methods == null) {
                return ApiResponse.failure("No methods in metadata");
            }

            Map<String, Object> targetMethod = null;
            for (Map<String, Object> method : methods) {
                if (methodName.equals(method.get("name"))) {
                    targetMethod = method;
                    break;
                }
            }
            if (targetMethod == null) {
                return ApiResponse.failure("Method not found: " + methodName);
            }

            @SuppressWarnings("unchecked")
            List<String> parameterTypes = (List<String>) targetMethod.get("parameterTypes");
            if (parameterTypes == null) parameterTypes = new ArrayList<>();

            List<String> parameterNames = new ArrayList<>();
            if (targetMethod.containsKey("parameters")) {
                @SuppressWarnings("unchecked")
                List<Map<String, Object>> parameters = (List<Map<String, Object>>) targetMethod.get("parameters");
                if (parameters != null) {
                    for (Map<String, Object> p : parameters) {
                        Object n = p.get("name");
                        parameterNames.add(n != null ? n.toString() : ("arg" + parameterNames.size()));
                    }
                }
            }
            if (parameterNames.isEmpty()) {
                for (int i = 0; i < parameterTypes.size(); i++) {
                    parameterNames.add("arg" + i);
                }
            }

            @SuppressWarnings("unchecked")
            List<Map<String, Object>> types = (List<Map<String, Object>>) schema.get("types");
            List<Map<String, Object>> parameterDetails = new ArrayList<>();
            for (int i = 0; i < parameterTypes.size(); i++) {
                String type = parameterTypes.get(i);
                String name = parameterNames.size() > i ? parameterNames.get(i) : ("arg" + i);
                Map<String, Object> detail = new HashMap<>();
                detail.put("name", name);
                detail.put("type", type);
                detail.put("order", i);
                boolean isArray = type.endsWith("[]");
                boolean isCollection = type.startsWith("java.util.List") || type.startsWith("java.util.Set");
                boolean isBasic = isBasicJavaType(type);
                detail.put("isBasicType", isBasic);
                detail.put("isCollection", isCollection);
                detail.put("isArray", isArray);
                if (!isBasic) {
                    List<Map<String, Object>> fields = getFieldsForType(type, types);
                    if (fields != null) detail.put("fields", fields);
                }
                parameterDetails.add(detail);
            }

            Map<String, Object> exampleAll = parameterExampleGenerator.generateParameterExample(schema, methodName);
            Map<String, Object> exampleByName = new LinkedHashMap<>();
            try {
                @SuppressWarnings("unchecked")
                List<Object> examples = (List<Object>) exampleAll.get("parameterExamples");
                for (int i = 0; examples != null && i < examples.size() && i < parameterNames.size(); i++) {
                    exampleByName.put(parameterNames.get(i), examples.get(i));
                }
            } catch (Exception ignore) {
            }

            String exampleJson;
            try {
                exampleJson = new com.fasterxml.jackson.databind.ObjectMapper()
                        .writerWithDefaultPrettyPrinter().writeValueAsString(exampleByName);
            } catch (Exception e) {
                exampleJson = "{}";
            }

            Map<String, Object> methodInfo = new HashMap<>();
            methodInfo.put("methodName", methodName);
            methodInfo.put("returnType", targetMethod.get("returnType"));
            methodInfo.put("parameterTypes", parameterTypes);
            methodInfo.put("parameterNames", parameterNames);
            methodInfo.put("parameters", parameterDetails);

            Map<String, Object> resp = new HashMap<>();
            resp.put("methodInfo", methodInfo);
            resp.put("parameterExample", exampleJson);
            resp.put("parameterTypes", parameterTypes);
            resp.put("parameterNames", parameterNames);
            resp.put("returnType", targetMethod.get("returnType"));

            return ApiResponse.success(resp);
        } catch (Exception e) {
            return ApiResponse.failure("Get method params failed: " + e.getMessage());
        }
    }

    // ==================== Application Tree endpoints ====================

    @GetMapping("/application-tree")
    public ApiResponse<List<ApplicationTree>> getApplicationTree() {
        try {
            return ApiResponse.success(nacosMetadataService.getApplicationTree());
        } catch (Exception e) {
            return ApiResponse.failure("Get application tree failed: " + e.getMessage());
        }
    }

    @GetMapping("/application-tree/{application}")
    public ApiResponse<ApplicationTree> getApplicationTreeByApplication(@PathVariable String application) {
        try {
            return ApiResponse.success(nacosMetadataService.getApplicationTreeByApplication(application));
        } catch (Exception e) {
            return ApiResponse.failure("Get application tree failed: " + e.getMessage());
        }
    }

    @GetMapping("/application-tree/swagger")
    public ApiResponse<Map<String, Object>> getSwaggerSpec(
            @RequestParam(required = false) String application) {
        try {
            return ApiResponse.success(nacosMetadataService.generateSwaggerSpec(application));
        } catch (Exception e) {
            return ApiResponse.failure("Generate swagger spec failed: " + e.getMessage());
        }
    }

    // ==================== Provider & Health endpoints ====================

    @GetMapping("/providers")
    public ApiResponse<Map<String, Object>> getProviders(
            @RequestParam String interfaceName,
            @RequestParam String application) {
        try {
            return ApiResponse.success(dubboGenericInvokeFactory.getServiceProviders(interfaceName));
        } catch (Exception e) {
            return ApiResponse.failure("Get providers failed: " + e.getMessage());
        }
    }

    @GetMapping("/health")
    public ApiResponse<Map<String, Object>> health() {
        Map<String, Object> health = new ConcurrentHashMap<>();
        health.put("status", "UP");
        health.put("timestamp", System.currentTimeMillis());
        health.put("concurrentRequests", concurrentRequests.get());
        return ApiResponse.success(health);
    }

    @GetMapping("/service-health")
    public ApiResponse<Map<String, Object>> checkServiceHealth(@RequestParam String interfaceName) {
        try {
            boolean available = dubboGenericInvokeFactory.isServiceAvailable(interfaceName);
            Map<String, Object> info = new ConcurrentHashMap<>();
            info.put("interface", interfaceName);
            info.put("available", available);
            info.put("timestamp", System.currentTimeMillis());
            return ApiResponse.success(info);
        } catch (Exception e) {
            return ApiResponse.failure("Check service health failed: " + e.getMessage());
        }
    }

    // ==================== Cache management endpoints ====================

    @PostMapping("/clear-cache")
    public ApiResponse<String> clearCache() {
        return ApiResponse.success("Cache cleared");
    }

    @PostMapping("/clear-service-cache")
    public ApiResponse<String> clearServiceCache(@RequestParam(required = false) String interfaceName) {
        try {
            if (StringUtils.isNotBlank(interfaceName)) {
                dubboGenericInvokeFactory.clearServiceCache(interfaceName);
                return ApiResponse.success("Service cache cleared: " + interfaceName);
            } else {
                dubboGenericInvokeFactory.clearAllServiceCache();
                return ApiResponse.success("All service caches cleared");
            }
        } catch (Exception e) {
            return ApiResponse.failure("Clear service cache failed: " + e.getMessage());
        }
    }

    @PostMapping("/clear-expired-cache")
    public ApiResponse<String> clearExpiredCache() {
        try {
            dubboGenericInvokeFactory.clearExpiredCache();
            return ApiResponse.success("Expired caches cleared");
        } catch (Exception e) {
            return ApiResponse.failure("Clear expired cache failed: " + e.getMessage());
        }
    }

    @GetMapping("/cache-stats")
    public ApiResponse<Map<String, Object>> getCacheStats() {
        try {
            return ApiResponse.success(dubboGenericInvokeFactory.getCacheStats());
        } catch (Exception e) {
            return ApiResponse.failure("Get cache stats failed: " + e.getMessage());
        }
    }

    // ==================== Diagnostics endpoints ====================

    @GetMapping("/diagnose-method")
    public ApiResponse<Map<String, Object>> diagnoseMethod(
            @RequestParam String interfaceName,
            @RequestParam String methodName,
            @RequestParam(required = false) String paramTypes) {
        try {
            String[] paramTypesArray = null;
            if (StringUtils.isNotBlank(paramTypes)) {
                paramTypesArray = paramTypes.split(",");
                for (int i = 0; i < paramTypesArray.length; i++) {
                    paramTypesArray[i] = paramTypesArray[i].trim();
                }
            }
            return ApiResponse.success(dubboGenericInvokeFactory.diagnoseMethodSignature(
                    interfaceName, methodName, paramTypesArray));
        } catch (Exception e) {
            return ApiResponse.failure("Diagnose method failed: " + e.getMessage());
        }
    }

    @PostMapping("/validate-params")
    public ApiResponse<Map<String, Object>> validateParams(@RequestBody Map<String, Object> request) {
        try {
            String[] paramTypes = null;
            Object[] params = null;

            if (request.containsKey("paramTypes")) {
                Object paramTypesObj = request.get("paramTypes");
                if (paramTypesObj instanceof List) {
                    List<?> paramTypesList = (List<?>) paramTypesObj;
                    paramTypes = new String[paramTypesList.size()];
                    for (int i = 0; i < paramTypesList.size(); i++) {
                        paramTypes[i] = paramTypesList.get(i).toString();
                    }
                }
            }

            if (request.containsKey("params")) {
                Object paramsObj = request.get("params");
                if (paramsObj instanceof List) {
                    params = ((List<?>) paramsObj).toArray();
                }
            }

            Map<String, Object> validation = new ConcurrentHashMap<>();
            validation.put("originalParamTypes", paramTypes);
            validation.put("originalParams", params);
            Object[] fixedParams = dubboGenericInvokeFactory.validateAndFixParams(paramTypes, params);
            validation.put("fixedParams", fixedParams);
            validation.put("validationPassed", true);

            return ApiResponse.success(validation);
        } catch (Exception e) {
            return ApiResponse.failure("Validate params failed: " + e.getMessage());
        }
    }

    @PostMapping("/recover-services")
    public ApiResponse<Map<String, Object>> recoverServices(@RequestParam(required = false) String interfaceName) {
        try {
            Map<String, Object> recovery = new ConcurrentHashMap<>();
            if (StringUtils.isNotBlank(interfaceName)) {
                dubboGenericInvokeFactory.clearServiceCache(interfaceName);
                boolean available = dubboGenericInvokeFactory.isServiceAvailable(interfaceName);
                recovery.put("interface", interfaceName);
                recovery.put("recovered", available);
                recovery.put("timestamp", System.currentTimeMillis());
            } else {
                Map<String, Object> stats = dubboGenericInvokeFactory.getCacheStats();
                recovery.put("action", "recover_all");
                recovery.put("beforeStats", stats);
                dubboGenericInvokeFactory.clearAllServiceCache();
                recovery.put("afterStats", dubboGenericInvokeFactory.getCacheStats());
                recovery.put("timestamp", System.currentTimeMillis());
            }
            return ApiResponse.success(recovery);
        } catch (Exception e) {
            return ApiResponse.failure("Recover services failed: " + e.getMessage());
        }
    }

    // ==================== Private helpers ====================

    private Map<String, Object> filterSchemaByMethod(Map<String, Object> schema, String methodName) {
        Map<String, Object> filteredSchema = new ConcurrentHashMap<>();
        if (schema.containsKey("canonicalName")) {
            filteredSchema.put("canonicalName", schema.get("canonicalName"));
        }
        if (schema.containsKey("methods")) {
            Object methodsObj = schema.get("methods");
            if (methodsObj instanceof List) {
                List<?> methods = (List<?>) methodsObj;
                List<Object> filteredMethods = new ArrayList<>();
                for (Object methodObj : methods) {
                    if (methodObj instanceof Map) {
                        Map<?, ?> method = (Map<?, ?>) methodObj;
                        if (methodName.equals(method.get("name"))) {
                            filteredMethods.add(enhanceMethodSchema(method, schema));
                            break;
                        }
                    }
                }
                if (!filteredMethods.isEmpty()) {
                    filteredSchema.put("methods", filteredMethods);
                }
            }
        }
        return filteredSchema;
    }

    private Map<String, Object> enhanceMethodSchema(Map<?, ?> method, Map<String, Object> schema) {
        Map<String, Object> enhancedMethod = new ConcurrentHashMap<>();
        enhancedMethod.put("methodName", method.get("name"));
        enhancedMethod.put("parameters", method.get("parameters"));

        if (method.containsKey("parameterTypes")) {
            Object paramTypesObj = method.get("parameterTypes");
            if (paramTypesObj instanceof List) {
                List<?> paramTypes = (List<?>) paramTypesObj;
                List<Object> enhancedParamTypes = new ArrayList<>();
                for (Object paramType : paramTypes) {
                    if (paramType instanceof String) {
                        Map<String, Object> typeSchema = findTypeSchema((String) paramType, schema);
                        enhancedParamTypes.add(typeSchema != null ? typeSchema : paramType);
                    } else {
                        enhancedParamTypes.add(paramType);
                    }
                }
                enhancedMethod.put("parameterTypes", enhancedParamTypes);
            }
        }

        if (method.containsKey("returnType")) {
            String returnType = (String) method.get("returnType");
            Map<String, Object> returnTypeSchema = findTypeSchema(returnType, schema);
            enhancedMethod.put("returnType", returnTypeSchema != null ? returnTypeSchema : returnType);
        }

        return enhancedMethod;
    }

    private Map<String, Object> findTypeSchema(String typeName, Map<String, Object> schema) {
        if (schema.containsKey("types")) {
            Object typesObj = schema.get("types");
            if (typesObj instanceof List) {
                List<?> types = (List<?>) typesObj;
                for (Object typeObj : types) {
                    if (typeObj instanceof Map) {
                        Map<?, ?> type = (Map<?, ?>) typeObj;
                        if (typeName.equals(type.get("type"))) {
                            return new ConcurrentHashMap<>((Map<String, Object>) type);
                        }
                    }
                }
            }
        }
        return null;
    }

    private static final Set<String> BASIC_TYPES = new HashSet<>(
            Arrays.asList("int", "long", "boolean", "double", "float", "short", "byte", "char"));

    private boolean isBasicJavaType(String type) {
        if (type == null) return true;
        return type.startsWith("java.lang.") ||
                BASIC_TYPES.contains(type) ||
                type.equals("java.math.BigDecimal") ||
                type.equals("java.util.Date");
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> getFieldsForType(String typeName, List<Map<String, Object>> types) {
        if (types == null) return null;
        String targetType = typeName;
        if (typeName != null && typeName.startsWith("java.util.List<")) {
            targetType = typeName.substring("java.util.List<".length(), typeName.length() - 1);
        }
        if (typeName != null && typeName.endsWith("[]")) {
            targetType = typeName.substring(0, typeName.length() - 2);
        }
        for (Map<String, Object> t : types) {
            if (targetType.equals(t.get("type"))) {
                Map<String, String> properties = (Map<String, String>) t.get("properties");
                if (properties == null) return null;
                List<Map<String, Object>> fields = new ArrayList<>();
                for (Map.Entry<String, String> entry : properties.entrySet()) {
                    Map<String, Object> f = new HashMap<>();
                    f.put("name", entry.getKey());
                    f.put("type", entry.getValue());
                    f.put("isBasicType", isBasicJavaType(entry.getValue()));
                    fields.add(f);
                }
                return fields;
            }
        }
        return null;
    }

    private boolean checkRateLimit() {
        if (concurrentRequests.get() >= MAX_CONCURRENT_REQUESTS) {
            return false;
        }
        long currentSecond = System.currentTimeMillis() / 1000;
        long last = lastSecond.get();
        if (currentSecond != last) {
            if (lastSecond.compareAndSet(last, currentSecond)) {
                requestsThisSecond.set(0);
            }
        }
        if (requestsThisSecond.incrementAndGet() > MAX_REQUESTS_PER_SECOND) {
            return false;
        }
        concurrentRequests.incrementAndGet();
        return true;
    }
}
