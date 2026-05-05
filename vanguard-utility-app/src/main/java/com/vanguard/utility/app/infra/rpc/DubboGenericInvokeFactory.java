package com.vanguard.utility.app.infra.rpc;

import cn.hutool.json.JSONUtil;
import org.apache.dubbo.config.ApplicationConfig;
import org.apache.dubbo.config.ReferenceConfig;
import org.apache.dubbo.config.RegistryConfig;
import org.apache.dubbo.config.ConsumerConfig;
import org.apache.dubbo.rpc.service.GenericService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.annotation.PostConstruct;
import javax.annotation.PreDestroy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Executors;

@Component
public class DubboGenericInvokeFactory {

    private static final Logger logger = LoggerFactory.getLogger(DubboGenericInvokeFactory.class);

    @Value("${spring.application.name}")
    private String applicationName;

    @Value("${dubbo.registry.address}")
    private String registryAddress;

    @Value("${dubbo.consumer.timeout:10000}")
    private int timeout;

    @Value("${dubbo.consumer.retries:0}")
    private int retries;

    @Value("${dubbo.consumer.connections:10}")
    private int connections;

    private final Map<String, ServiceCacheEntry> serviceCache = new ConcurrentHashMap<>();
    private final Map<String, CompletableFuture<Object>> asyncCallCache = new ConcurrentHashMap<>();
    private static final long CACHE_EXPIRE_TIME = 5 * 60 * 1000;
    private final ScheduledExecutorService scheduledExecutor = Executors.newScheduledThreadPool(2);

    private static class ServiceCacheEntry {
        private final GenericService service;
        private final long timestamp;
        private boolean healthy;
        private int failureCount;

        public ServiceCacheEntry(GenericService service, boolean healthy) {
            this.service = service;
            this.timestamp = System.currentTimeMillis();
            this.healthy = healthy;
            this.failureCount = 0;
        }

        public GenericService getService() { return service; }
        public long getTimestamp() { return timestamp; }
        public boolean isHealthy() { return healthy; }
        public boolean isExpired() { return System.currentTimeMillis() - timestamp > CACHE_EXPIRE_TIME; }
        public int getFailureCount() { return failureCount; }
        public void incrementFailureCount() { this.failureCount++; }
        public void resetFailureCount() { this.failureCount = 0; this.healthy = true; }
    }

    @PostConstruct
    public void init() {
        scheduledExecutor.scheduleAtFixedRate(this::clearExpiredCache, 5, 5, TimeUnit.MINUTES);
        scheduledExecutor.scheduleAtFixedRate(() -> {
            Map<String, Object> stats = getCacheStats();
            logger.info("Service cache stats: {}", stats);
        }, 10, 10, TimeUnit.MINUTES);
        scheduledExecutor.scheduleAtFixedRate(this::checkUnhealthyServices, 30, 30, TimeUnit.SECONDS);
    }

    private void checkUnhealthyServices() {
        for (Map.Entry<String, ServiceCacheEntry> entry : serviceCache.entrySet()) {
            String interfaceName = entry.getKey();
            ServiceCacheEntry cacheEntry = entry.getValue();

            if (!cacheEntry.isHealthy() && cacheEntry.getFailureCount() > 0) {
                try {
                    logger.info("Checking recovery for unhealthy service: {}", interfaceName);
                    serviceCache.remove(interfaceName);
                    GenericService service = initGenericService(interfaceName, null, null, null, null);
                    if (service != null) {
                        serviceCache.put(interfaceName, new ServiceCacheEntry(service, true));
                        logger.info("Service {} recovered successfully", interfaceName);
                    }
                } catch (Exception e) {
                    logger.debug("Service {} still unavailable: {}", interfaceName, e.getMessage());
                }
            }
        }
    }

    public Object invoke(String interfaceName, String methodName, String[] paramTypes, Object[] params) {
        return invoke(interfaceName, methodName, paramTypes, params, null, null, null, null);
    }

    public Object invoke(String interfaceName, String methodName, String[] paramTypes, Object[] params,
                         String group, String version, String url, Integer timeoutMs) {
        return invokeWithRetry(interfaceName, methodName, paramTypes, params, 3, group, version, url, timeoutMs);
    }

    public <T> T invoke(String interfaceName, String methodName, String[] paramTypes, Object[] params, Class<T> clazz) {
        Object result = invoke(interfaceName, methodName, paramTypes, params);
        if (result != null) {
            return JSONUtil.toBean(JSONUtil.toJsonStr(result), clazz);
        }
        return null;
    }

    public Object invokeWithRetry(String interfaceName, String methodName, String[] paramTypes, Object[] params,
                                  int maxRetries, String group, String version, String url, Integer timeoutMs) {
        Exception lastException = null;

        String[] optimizedParamTypes = optimizeParamTypes(paramTypes);
        Object[] optimizedParams = optimizeParams(params);
        Object[] fixedParams = validateAndFixParams(optimizedParamTypes, optimizedParams);

        for (int attempt = 1; attempt <= maxRetries; attempt++) {
            try {
                GenericService genericService = getOrInitGenericService(interfaceName, group, version, url, timeoutMs);
                Object result = genericService.$invoke(methodName, optimizedParamTypes, fixedParams);

                if (attempt > 1) {
                    logger.info("Dubbo invoke succeeded on attempt {} for interface: {}, method: {}",
                            attempt, interfaceName, methodName);
                }
                return result;

            } catch (Exception e) {
                lastException = e;
                String errorMsg = e.getMessage();

                if (errorMsg != null && errorMsg.contains("NoSuchMethodException")) {
                    logger.error("Method signature mismatch for interface: {}, method: {}, paramTypes: {}, error: {}",
                            interfaceName, methodName, Arrays.toString(optimizedParamTypes), errorMsg);

                    if (!Arrays.equals(paramTypes, optimizedParamTypes)) {
                        logger.info("Retrying with original parameter types for interface: {}, method: {}",
                                interfaceName, methodName);
                        try {
                            GenericService genericService = getOrInitGenericService(interfaceName, group, version, url, timeoutMs);
                            return genericService.$invoke(methodName, paramTypes, params);
                        } catch (Exception retryException) {
                            logger.error("Retry with original types also failed: {}", retryException.getMessage());
                        }
                    }
                    throw new RuntimeException("Method signature mismatch: " + errorMsg, e);
                }

                if (errorMsg != null && errorMsg.contains("No provider available")) {
                    logger.warn("No provider available for service {} on attempt {}/{}: {}",
                            interfaceName, attempt, maxRetries, errorMsg);

                    if (attempt < maxRetries) {
                        try {
                            Thread.sleep(1000 * attempt);
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                            throw new RuntimeException("Retry interrupted", ie);
                        }
                        markServiceUnhealthy(interfaceName);
                        continue;
                    }
                }

                logger.error("Dubbo invoke failed for interface: {}, method: {}, attempt: {}/{}, error: {}",
                        interfaceName, methodName, attempt, maxRetries, e.getMessage());

                if (errorMsg == null || !errorMsg.contains("No provider available")) {
                    throw e;
                }
            }
        }

        logger.error("Dubbo invoke failed after {} attempts for interface: {}, method: {}",
                maxRetries, interfaceName, methodName);
        throw new RuntimeException("Service unavailable after " + maxRetries + " attempts", lastException);
    }

    public CompletableFuture<Object> invokeAsync(String interfaceName, String methodName, String[] paramTypes, Object[] params) {
        String cacheKey = generateCacheKey(interfaceName, methodName, paramTypes, params);

        CompletableFuture<Object> existingFuture = asyncCallCache.get(cacheKey);
        if (existingFuture != null && !existingFuture.isDone()) {
            logger.debug("Reusing existing async call for key: {}", cacheKey);
            return existingFuture;
        }

        CompletableFuture<Object> future = CompletableFuture.supplyAsync(() -> {
            try {
                return invoke(interfaceName, methodName, paramTypes, params);
            } finally {
                asyncCallCache.remove(cacheKey);
            }
        });

        CompletableFuture<Object> timeoutFuture = new CompletableFuture<>();

        scheduledExecutor.schedule(() -> {
            if (!future.isDone()) {
                logger.error("Async call timeout for interface: {}, method: {}", interfaceName, methodName);
                asyncCallCache.remove(cacheKey);
                timeoutFuture.completeExceptionally(new RuntimeException("Call timeout"));
            }
        }, timeout, TimeUnit.MILLISECONDS);

        future.whenComplete((result, throwable) -> {
            if (throwable != null) {
                timeoutFuture.completeExceptionally(throwable);
            } else {
                timeoutFuture.complete(result);
            }
        });

        asyncCallCache.put(cacheKey, timeoutFuture);
        return timeoutFuture;
    }

    private String[] optimizeParamTypes(String[] paramTypes) {
        if (paramTypes == null) {
            return null;
        }
        String[] optimized = new String[paramTypes.length];
        for (int i = 0; i < paramTypes.length; i++) {
            String type = paramTypes[i];
            if (type != null) {
                if (type.contains("DTO") && !type.startsWith("java.lang")) {
                    optimized[i] = type;
                } else if (type.equals("java.lang.String")) {
                    optimized[i] = "java.lang.String";
                } else if (type.equals("java.lang.Integer")) {
                    optimized[i] = "java.lang.Integer";
                } else if (type.equals("java.lang.Long")) {
                    optimized[i] = "java.lang.Long";
                } else if (type.equals("java.lang.Boolean")) {
                    optimized[i] = "java.lang.Boolean";
                } else if (type.equals("List")) {
                    optimized[i] = "List";
                } else if (type.equals("java.util.Map")) {
                    optimized[i] = "java.util.Map";
                } else {
                    optimized[i] = type;
                }
            } else {
                optimized[i] = type;
            }
        }
        logger.debug("Optimized param types: {} -> {}", Arrays.toString(paramTypes), Arrays.toString(optimized));
        return optimized;
    }

    private Object[] optimizeParams(Object[] params) {
        if (params == null) {
            return null;
        }
        Object[] optimized = new Object[params.length];
        for (int i = 0; i < params.length; i++) {
            Object param = params[i];
            if (param != null) {
                if (param instanceof String || param instanceof Number || param instanceof Boolean
                        || param instanceof List || param instanceof Map) {
                    optimized[i] = param;
                } else {
                    try {
                        String json = JSONUtil.toJsonStr(param);
                        optimized[i] = JSONUtil.parse(json);
                    } catch (Exception e) {
                        logger.warn("Failed to optimize param at index {}: {}", i, e.getMessage());
                        optimized[i] = param;
                    }
                }
            } else {
                optimized[i] = param;
            }
        }
        return optimized;
    }

    public Object[] validateAndFixParams(String[] paramTypes, Object[] params) {
        if (paramTypes == null || params == null || paramTypes.length != params.length) {
            return params;
        }

        Object[] fixedParams = new Object[params.length];

        for (int i = 0; i < paramTypes.length; i++) {
            String paramType = paramTypes[i];
            Object param = params[i];

            if (param == null) {
                fixedParams[i] = null;
                continue;
            }

            if (paramType.contains("DTO") || paramType.contains("Model") || paramType.contains("Entity")) {
                if (param instanceof List) {
                    List<?> list = (List<?>) param;
                    if (!list.isEmpty() && list.size() == 1) {
                        logger.warn("Parameter type mismatch: expected DTO but got List with single element, extracting");
                        fixedParams[i] = list.get(0);
                    } else {
                        fixedParams[i] = param;
                    }
                } else if (param instanceof Map) {
                    fixedParams[i] = param;
                } else {
                    try {
                        String json = JSONUtil.toJsonStr(param);
                        fixedParams[i] = JSONUtil.parse(json);
                    } catch (Exception e) {
                        logger.warn("Failed to convert param at index {} to DTO: {}", i, e.getMessage());
                        fixedParams[i] = param;
                    }
                }
            } else if (paramType.equals("List")) {
                if (param instanceof List) {
                    fixedParams[i] = param;
                } else {
                    logger.warn("Parameter type mismatch: expected List but got single object, wrapping");
                    List<Object> list = new ArrayList<>();
                    list.add(param);
                    fixedParams[i] = list;
                }
            } else {
                fixedParams[i] = param;
            }
        }

        return fixedParams;
    }

    private String generateCacheKey(String interfaceName, String methodName, String[] paramTypes, Object[] params) {
        StringBuilder key = new StringBuilder();
        key.append(interfaceName).append(".").append(methodName);
        if (paramTypes != null) {
            for (String type : paramTypes) {
                key.append(".").append(type);
            }
        }
        return key.toString();
    }

    private GenericService getOrInitGenericService(String interfaceName, String group, String version, String url, Integer timeoutMs) {
        // Point-to-point invocation: skip cache
        if (url != null && !url.isEmpty()) {
            return initGenericService(interfaceName, group, version, url, timeoutMs);
        }

        ServiceCacheEntry cacheEntry = serviceCache.get(interfaceName);

        if (cacheEntry != null && !cacheEntry.isExpired() && cacheEntry.isHealthy()) {
            logger.debug("Using cached service for interface: {}", interfaceName);
            return cacheEntry.getService();
        }

        logger.info("Initializing new service for interface: {} (cache expired or unhealthy)", interfaceName);
        GenericService service = initGenericService(interfaceName, group, version, null, timeoutMs);
        serviceCache.put(interfaceName, new ServiceCacheEntry(service, true));
        return service;
    }

    private GenericService initGenericService(String interfaceName, String group, String version, String url, Integer timeoutMs) {
        try {
            ReferenceConfig<GenericService> reference = new ReferenceConfig<>();

            ApplicationConfig application = new ApplicationConfig(applicationName);
            reference.setApplication(application);

            RegistryConfig registry = new RegistryConfig(registryAddress);
            reference.setRegistry(registry);

            ConsumerConfig consumerConfig = new ConsumerConfig();
            consumerConfig.setTimeout(timeoutMs != null && timeoutMs > 0 ? timeoutMs : timeout);
            consumerConfig.setRetries(retries);
            consumerConfig.setConnections(connections);
            consumerConfig.setCheck(false);
            consumerConfig.setLazy(true);
            reference.setConsumer(consumerConfig);

            reference.setInterface(interfaceName);
            reference.setGeneric("true");
            reference.setLoadbalance("roundrobin");
            reference.setCluster("failfast");

            if (group != null && !group.isEmpty()) {
                reference.setGroup(group);
            }
            if (version != null && !version.isEmpty()) {
                reference.setVersion(version);
            }
            if (url != null && !url.isEmpty()) {
                reference.setUrl(url);
            }

            logger.info("Initializing GenericService for interface: {}", interfaceName);
            return reference.get();
        } catch (Exception e) {
            logger.error("Failed to initialize GenericService for interface: {}, error: {}",
                    interfaceName, e.getMessage());
            throw e;
        }
    }

    private void markServiceUnhealthy(String interfaceName) {
        ServiceCacheEntry cacheEntry = serviceCache.get(interfaceName);
        if (cacheEntry != null) {
            cacheEntry.incrementFailureCount();
            logger.warn("Marked service {} as unhealthy, failure count: {}",
                    interfaceName, cacheEntry.getFailureCount());

            if (cacheEntry.getFailureCount() >= 3) {
                serviceCache.remove(interfaceName);
                logger.info("Removed unhealthy service {} from cache after {} failures",
                        interfaceName, cacheEntry.getFailureCount());
            }
        }
    }

    private void markServiceHealthy(String interfaceName) {
        ServiceCacheEntry cacheEntry = serviceCache.get(interfaceName);
        if (cacheEntry != null) {
            cacheEntry.resetFailureCount();
            logger.debug("Marked service {} as healthy", interfaceName);
        }
    }

    public boolean isServiceAvailable(String interfaceName) {
        try {
            GenericService genericService = getOrInitGenericService(interfaceName, null, null, null, null);
            boolean available = genericService != null;

            if (available) {
                markServiceHealthy(interfaceName);
            } else {
                markServiceUnhealthy(interfaceName);
            }
            return available;
        } catch (Exception e) {
            logger.warn("Service {} is not available: {}", interfaceName, e.getMessage());
            markServiceUnhealthy(interfaceName);
            return false;
        }
    }

    public Map<String, Object> getServiceProviders(String interfaceName) {
        Map<String, Object> providerInfo = new ConcurrentHashMap<>();
        try {
            GenericService genericService = getOrInitGenericService(interfaceName, null, null, null, null);
            if (genericService != null) {
                providerInfo.put("available", true);
                providerInfo.put("interface", interfaceName);
                providerInfo.put("timestamp", System.currentTimeMillis());
            } else {
                providerInfo.put("available", false);
                providerInfo.put("error", "Service not found");
            }
        } catch (Exception e) {
            providerInfo.put("available", false);
            providerInfo.put("error", e.getMessage());
        }
        return providerInfo;
    }

    public void clearServiceCache(String interfaceName) {
        serviceCache.remove(interfaceName);
        logger.info("Cleared cache for service: {}", interfaceName);
    }

    public void clearAllServiceCache() {
        serviceCache.clear();
        asyncCallCache.clear();
        logger.info("Cleared all service caches");
    }

    public void clearExpiredCache() {
        int removedCount = 0;
        for (Map.Entry<String, ServiceCacheEntry> entry : serviceCache.entrySet()) {
            if (entry.getValue().isExpired()) {
                serviceCache.remove(entry.getKey());
                removedCount++;
            }
        }
        if (removedCount > 0) {
            logger.info("Cleared {} expired service caches", removedCount);
        }
    }

    public Map<String, Object> diagnoseMethodSignature(String interfaceName, String methodName, String[] paramTypes) {
        Map<String, Object> diagnosis = new ConcurrentHashMap<>();

        try {
            GenericService genericService = getOrInitGenericService(interfaceName, null, null, null, null);
            if (genericService != null) {
                diagnosis.put("serviceAvailable", true);
                diagnosis.put("interface", interfaceName);
                diagnosis.put("method", methodName);
                diagnosis.put("paramTypes", paramTypes);

                String[][] typeVariations = {
                        paramTypes,
                        optimizeParamTypes(paramTypes),
                        new String[paramTypes.length]
                };

                for (int i = 0; i < typeVariations.length; i++) {
                    try {
                        Object[] testParams = new Object[paramTypes.length];
                        genericService.$invoke(methodName, typeVariations[i], testParams);
                        diagnosis.put("workingTypeVariation", i);
                        diagnosis.put("workingParamTypes", typeVariations[i]);
                        break;
                    } catch (Exception e) {
                        diagnosis.put("typeVariation_" + i + "_error", e.getMessage());
                    }
                }
            } else {
                diagnosis.put("serviceAvailable", false);
                diagnosis.put("error", "Service not available");
            }
        } catch (Exception e) {
            diagnosis.put("serviceAvailable", false);
            diagnosis.put("error", e.getMessage());
        }

        return diagnosis;
    }

    public Map<String, Object> getCacheStats() {
        Map<String, Object> stats = new ConcurrentHashMap<>();
        stats.put("serviceCacheSize", serviceCache.size());
        stats.put("asyncCallCacheSize", asyncCallCache.size());

        int healthyCount = 0;
        int unhealthyCount = 0;
        int expiredCount = 0;

        for (ServiceCacheEntry entry : serviceCache.values()) {
            if (entry.isExpired()) {
                expiredCount++;
            } else if (entry.isHealthy()) {
                healthyCount++;
            } else {
                unhealthyCount++;
            }
        }

        stats.put("healthyServices", healthyCount);
        stats.put("unhealthyServices", unhealthyCount);
        stats.put("expiredServices", expiredCount);
        stats.put("cachedServices", new ArrayList<>(serviceCache.keySet()));

        return stats;
    }

    @PreDestroy
    public void destroy() {
        if (!scheduledExecutor.isShutdown()) {
            scheduledExecutor.shutdown();
            try {
                if (!scheduledExecutor.awaitTermination(5, TimeUnit.SECONDS)) {
                    scheduledExecutor.shutdownNow();
                }
            } catch (InterruptedException e) {
                scheduledExecutor.shutdownNow();
                Thread.currentThread().interrupt();
            }
        }
    }
}
