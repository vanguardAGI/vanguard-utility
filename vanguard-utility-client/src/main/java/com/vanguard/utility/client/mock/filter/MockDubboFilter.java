package com.vanguard.utility.client.mock.filter;

import cn.hutool.json.JSONUtil;
import com.vanguard.utility.client.mock.MockContext;
import com.vanguard.utility.client.mock.MockResult;
import com.vanguard.utility.client.mock.MockService;
import org.apache.dubbo.config.ApplicationConfig;
import org.apache.dubbo.config.ReferenceConfig;
import org.apache.dubbo.config.RegistryConfig;
import org.apache.dubbo.common.constants.CommonConstants;
import org.apache.dubbo.common.extension.Activate;
import org.apache.dubbo.rpc.Filter;
import org.apache.dubbo.rpc.Invocation;
import org.apache.dubbo.rpc.Invoker;
import org.apache.dubbo.rpc.Result;
import org.apache.dubbo.rpc.RpcContext;
import org.apache.dubbo.rpc.RpcException;
import org.apache.dubbo.rpc.RpcInvocation;
import org.apache.dubbo.rpc.AsyncRpcResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Activate(group = CommonConstants.CONSUMER, order = -10000)
public class MockDubboFilter implements Filter {

    private static final Logger logger = LoggerFactory.getLogger(MockDubboFilter.class);

    private static volatile MockService mockServiceProxy;
    private static volatile long lastProxyFailureTime;
    private static final Object LOCK = new Object();
    private static final long PROXY_RETRY_COOLDOWN_MS = 30_000;

    private static final String MOCK_SCENE_KEY = "mock.scene";
    private static final String SKIP_MOCK_KEY = "mock.skip";
    private static final String DEFAULT_SCENE = "default";

    @Override
    public Result invoke(Invoker<?> invoker, Invocation invocation) throws RpcException {
        String serviceName = invoker.getInterface().getName();
        String methodName = invocation.getMethodName();

        // Skip MockService itself to avoid infinite loop
        if (MockService.class.getName().equals(serviceName)) {
            return invoker.invoke(invocation);
        }

        // Skip if mock is explicitly disabled for this call
        String skipMock = invocation.getAttachment(SKIP_MOCK_KEY);
        if ("true".equals(skipMock)) {
            return invoker.invoke(invocation);
        }

        try {
            MockService proxy = getMockServiceProxy();
            if (proxy == null) {
                logger.debug("MockService proxy not available, proceeding with real call: {}#{}", serviceName, methodName);
                return invoker.invoke(invocation);
            }

            // Build MockContext
            MockContext context = new MockContext();
            context.setScene(getScene(invocation));
            context.setServiceName(serviceName);
            context.setMethodName(methodName);
            context.setArguments(invocation.getArguments());
            Class<?>[] parameterTypes = invocation.getParameterTypes();
            if (parameterTypes != null) {
                String[] typeNames = new String[parameterTypes.length];
                for (int i = 0; i < parameterTypes.length; i++) {
                    typeNames[i] = parameterTypes[i].getName();
                }
                context.setParamTypes(typeNames);
            }

            // Call MockService
            MockResult result = proxy.mock(context);

            if (result != null && result.isEnable()) {
                // Handle delay
                if (result.getDelayMs() != null && result.getDelayMs() > 0) {
                    try {
                        Thread.sleep(result.getDelayMs());
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }

                // Handle mock exception — throw on consumer side
                if (result.getExceptionMessage() != null && !result.getExceptionMessage().isEmpty()) {
                    logger.info("Mock exception for {}#{}: {}", serviceName, methodName, result.getExceptionMessage());
                    throw new RuntimeException(result.getExceptionMessage());
                }

                logger.info("Mock enabled for {}#{}, returning mock response", serviceName, methodName);
                Object mockValue = deserializeMockContent(result.getContent(), invocation);
                return AsyncRpcResult.newDefaultAsyncResult(mockValue, invocation);
            }

        } catch (RuntimeException e) {
            // Re-throw mock exceptions directly
            if (e.getMessage() != null && e.getMessage().startsWith("Mock exception")) {
                throw e;
            }
            logger.warn("Mock check failed for {}#{}: {}, proceeding with real call",
                    serviceName, methodName, e.getMessage());
        } catch (Exception e) {
            logger.warn("Mock check failed for {}#{}: {}, proceeding with real call",
                    serviceName, methodName, e.getMessage());
        }

        return invoker.invoke(invocation);
    }

    private String getScene(Invocation invocation) {
        // 1. Check invocation attachment
        String scene = invocation.getAttachment(MOCK_SCENE_KEY);
        if (scene != null && !scene.isEmpty()) {
            return scene;
        }
        // 2. Check RpcContext
        scene = RpcContext.getContext().getAttachment(MOCK_SCENE_KEY);
        if (scene != null && !scene.isEmpty()) {
            return scene;
        }
        return DEFAULT_SCENE;
    }

    /**
     * Deserialize mock content based on the method's declared return type.
     */
    private Object deserializeMockContent(String content, Invocation invocation) {
        if (content == null || content.isEmpty()) {
            return null;
        }

        Class<?> returnType = null;
        if (invocation instanceof RpcInvocation) {
            returnType = ((RpcInvocation) invocation).getReturnType();
        }

        // void
        if (returnType == void.class || returnType == Void.class) {
            return null;
        }

        // String — return as-is
        if (returnType == String.class) {
            return content;
        }

        // Primitive / wrapper types
        if (returnType != null && returnType.isPrimitive()) {
            return parsePrimitive(content, returnType);
        }
        if (returnType != null && isWrapperType(returnType)) {
            return parseWrapper(content, returnType);
        }

        // JSON object/array — try to deserialize to return type
        if (content.startsWith("{") || content.startsWith("[")) {
            if (returnType != null && returnType != Object.class) {
                try {
                    return JSONUtil.toBean(content, returnType);
                } catch (Exception e) {
                    logger.debug("Failed to deserialize mock content to {}: {}", returnType.getName(), e.getMessage());
                }
            }
            // Fallback: return as JSONObject/JSONArray
            try {
                if (content.startsWith("{")) {
                    return JSONUtil.parseObj(content);
                } else {
                    return JSONUtil.parseArray(content);
                }
            } catch (Exception e) {
                logger.debug("Mock content is not valid JSON, returning as string");
            }
        }

        return content;
    }

    private Object parsePrimitive(String value, Class<?> type) {
        try {
            if (type == int.class) return Integer.parseInt(value);
            if (type == long.class) return Long.parseLong(value);
            if (type == boolean.class) return Boolean.parseBoolean(value);
            if (type == double.class) return Double.parseDouble(value);
            if (type == float.class) return Float.parseFloat(value);
            if (type == short.class) return Short.parseShort(value);
            if (type == byte.class) return Byte.parseByte(value);
        } catch (NumberFormatException e) {
            logger.debug("Failed to parse '{}' as {}", value, type.getName());
        }
        return value;
    }

    private Object parseWrapper(String value, Class<?> type) {
        try {
            if (type == Integer.class) return Integer.parseInt(value);
            if (type == Long.class) return Long.parseLong(value);
            if (type == Boolean.class) return Boolean.parseBoolean(value);
            if (type == Double.class) return Double.parseDouble(value);
            if (type == Float.class) return Float.parseFloat(value);
            if (type == Short.class) return Short.parseShort(value);
            if (type == Byte.class) return Byte.parseByte(value);
        } catch (NumberFormatException e) {
            logger.debug("Failed to parse '{}' as {}", value, type.getName());
        }
        return value;
    }

    private boolean isWrapperType(Class<?> type) {
        return type == Integer.class || type == Long.class || type == Boolean.class
                || type == Double.class || type == Float.class || type == Short.class
                || type == Byte.class || type == Character.class;
    }

    private static MockService getMockServiceProxy() {
        if (mockServiceProxy == null) {
            // Cooldown: avoid thundering herd on proxy init failure
            long now = System.currentTimeMillis();
            if (lastProxyFailureTime > 0 && (now - lastProxyFailureTime) < PROXY_RETRY_COOLDOWN_MS) {
                return null;
            }
            synchronized (LOCK) {
                if (mockServiceProxy == null) {
                    try {
                        ReferenceConfig<MockService> reference = new ReferenceConfig<>();
                        reference.setInterface(MockService.class);

                        // Read registry from system properties
                        String registryAddress = System.getProperty("dubbo.registry.address");
                        if (registryAddress != null && !registryAddress.isEmpty()) {
                            RegistryConfig registry = new RegistryConfig(registryAddress);
                            reference.setRegistry(registry);
                        }

                        String appName = System.getProperty("spring.application.name");
                        if (appName == null || appName.isEmpty()) {
                            appName = "mock-filter-consumer";
                        }
                        reference.setApplication(new ApplicationConfig(appName));
                        reference.setCheck(false);
                        reference.setTimeout(3000);
                        reference.setRetries(0);

                        mockServiceProxy = reference.get();
                        lastProxyFailureTime = 0;
                        logger.info("MockService proxy initialized successfully");
                    } catch (Exception e) {
                        lastProxyFailureTime = System.currentTimeMillis();
                        logger.warn("Failed to initialize MockService proxy: {}", e.getMessage());
                    }
                }
            }
        }
        return mockServiceProxy;
    }
}
