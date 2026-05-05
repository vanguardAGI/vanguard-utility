package com.vanguard.utility.app.service;

import com.alibaba.nacos.api.NacosFactory;
import com.alibaba.nacos.api.config.ConfigService;
import com.alibaba.nacos.api.naming.NamingService;
import com.alibaba.nacos.api.naming.pojo.Instance;
import com.alibaba.nacos.api.exception.NacosException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vanguard.utility.app.model.ApplicationTree;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.annotation.PostConstruct;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.HttpURLConnection;
import java.net.URL;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class NacosMetadataService {

    private static final Logger logger = LoggerFactory.getLogger(NacosMetadataService.class);

    private static final String PROVIDER_BIZ_SPLIT = ":::provider:";
    private static final String CONSUMER_BIZ_SPLIT = ":::consumer:";
    private static final String DUBBO_GROUP = "dubbo";
    private static final long CONFIG_TIMEOUT_MS = 5000L;

    @Value("${dubbo.registry.address}")
    private String nacosAddress;

    @Value("${dubbo.registry.parameters.namespace:public}")
    private String namespace;

    @Value("${dubbo.registry.parameters.username:nacos}")
    private String username;

    @Value("${dubbo.registry.parameters.password:nacos}")
    private String password;

    private ConfigService configService;
    private NamingService namingService;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @PostConstruct
    public void init() {
        try {
            Properties properties = new Properties();
            properties.put("serverAddr", extractServerAddr(nacosAddress));
            properties.put("namespace", namespace);
            properties.put("username", username);
            properties.put("password", password);

            configService = NacosFactory.createConfigService(properties);
            namingService = NacosFactory.createNamingService(properties);
            logger.info("Nacos ConfigService and NamingService initialized successfully");
        } catch (NacosException e) {
            logger.error("Failed to initialize Nacos services", e);
        }
    }

    private String extractServerAddr(String address) {
        if (address.startsWith("nacos://")) {
            return address.substring(8);
        }
        return address;
    }

    private String buildProviderDataId(String interfaceName, String application) {
        return interfaceName + PROVIDER_BIZ_SPLIT + application;
    }

    private String extractInterfaceName(String dataId, boolean isProvider) {
        String split = isProvider ? PROVIDER_BIZ_SPLIT : CONSUMER_BIZ_SPLIT;
        int index = dataId.indexOf(split);
        if (index > 0) {
            return dataId.substring(0, index);
        }
        return dataId;
    }

    private String extractApplicationName(String dataId, boolean isProvider) {
        String split = isProvider ? PROVIDER_BIZ_SPLIT : CONSUMER_BIZ_SPLIT;
        int index = dataId.indexOf(split);
        if (index > 0 && index + split.length() < dataId.length()) {
            return dataId.substring(index + split.length());
        }
        return null;
    }

    public Map<String, Object> getServiceMetadata(String interfaceName, String application) {
        try {
            if (configService == null) {
                logger.warn("Nacos ConfigService not initialized");
                return null;
            }

            String dataId = buildProviderDataId(interfaceName, application);
            logger.debug("Fetching service metadata: dataId={}, group={}", dataId, DUBBO_GROUP);

            String content = configService.getConfig(dataId, DUBBO_GROUP, CONFIG_TIMEOUT_MS);

            if (content == null || content.trim().isEmpty()) {
                logger.warn("Service metadata not found: dataId={}", dataId);
                return null;
            }

            @SuppressWarnings("unchecked")
            Map<String, Object> contentMap = objectMapper.readValue(content, Map.class);

            Map<String, Object> result = new HashMap<>();
            result.put("canonicalName", interfaceName);

            Object methodsObj = contentMap.get("methods");
            result.put("methods", methodsObj != null ? methodsObj : new ArrayList<>());

            Object typesObj = contentMap.get("types");
            result.put("types", typesObj != null ? typesObj : new ArrayList<>());

            return result;

        } catch (Exception e) {
            logger.error("Failed to get service metadata: interfaceName={}, application={}", interfaceName, application, e);
            return null;
        }
    }

    public List<String> getServiceMethods(String interfaceName, String application) {
        try {
            Map<String, Object> metadata = getServiceMetadata(interfaceName, application);
            if (metadata == null || metadata.get("methods") == null) {
                return new ArrayList<>();
            }

            @SuppressWarnings("unchecked")
            List<Map<String, Object>> methods = (List<Map<String, Object>>) metadata.get("methods");
            List<String> methodNames = new ArrayList<>();
            for (Map<String, Object> method : methods) {
                methodNames.add((String) method.get("name"));
            }
            return methodNames;
        } catch (Exception e) {
            logger.error("Failed to get service methods: {} - {}", interfaceName, application, e);
            return new ArrayList<>();
        }
    }

    public List<String> listProviderByInterface(String interfaceName) {
        List<String> applications = new ArrayList<>();
        try {
            List<String> allDataIds = getAllConfigDataIds();
            for (String dataId : allDataIds) {
                String origin = StringUtils.substringBefore(dataId, PROVIDER_BIZ_SPLIT);
                if (StringUtils.isNotBlank(origin) && origin.contains(interfaceName)) {
                    String app = StringUtils.substringAfter(dataId, PROVIDER_BIZ_SPLIT);
                    if (StringUtils.isNotBlank(app) && !applications.contains(app)) {
                        applications.add(app);
                    }
                }
            }
            logger.info("Found {} provider applications for interface {}", applications.size(), interfaceName);
        } catch (Exception e) {
            logger.warn("Failed to list providers by interface: {}", e.getMessage());
        }
        return applications;
    }

    public List<String> listInterfaceByProvider(String application) {
        List<String> interfaces = new ArrayList<>();
        try {
            List<String> allDataIds = getAllConfigDataIds();
            for (String dataId : allDataIds) {
                String app = StringUtils.substringAfter(dataId, PROVIDER_BIZ_SPLIT);
                if (StringUtils.equals(app, application)) {
                    String iface = StringUtils.substringBefore(dataId, PROVIDER_BIZ_SPLIT);
                    if (StringUtils.isNotBlank(iface) && !interfaces.contains(iface)) {
                        interfaces.add(iface);
                    }
                }
            }
            logger.info("Found {} interfaces for application {}", interfaces.size(), application);
        } catch (Exception e) {
            logger.warn("Failed to list interfaces by provider: {}", e.getMessage());
        }
        return interfaces;
    }

    private List<String> getAllConfigDataIds() {
        List<String> dataIds = new ArrayList<>();
        try {
            String serverAddr = extractServerAddr(nacosAddress);
            String baseUrl = "http://" + serverAddr + "/nacos/v1/cs/configs";

            int pageNo = 1;
            int pageSize = 100;
            boolean hasMore = true;

            while (hasMore) {
                HttpURLConnection connection = null;
                try {
                    String url = baseUrl + "?search=accurate&dataId=&group=" + DUBBO_GROUP
                            + "&pageNo=" + pageNo + "&pageSize=" + pageSize;

                    connection = openHttpConnection(url);
                    int responseCode = connection.getResponseCode();

                    if (responseCode == 200) {
                        String responseBody = readResponse(connection);
                        @SuppressWarnings("unchecked")
                        Map<String, Object> responseMap = objectMapper.readValue(responseBody, Map.class);

                        Object pageItems = responseMap.get("pageItems");
                        if (pageItems == null) {
                            pageItems = responseMap.getOrDefault("data", responseMap.get("list"));
                        }

                        if (pageItems instanceof List) {
                            @SuppressWarnings("unchecked")
                            List<Map<String, Object>> items = (List<Map<String, Object>>) pageItems;

                            if (items.isEmpty()) {
                                hasMore = false;
                            } else {
                                for (Map<String, Object> item : items) {
                                    String dataId = (String) item.get("dataId");
                                    if (dataId != null && dataId.contains(PROVIDER_BIZ_SPLIT)) {
                                        dataIds.add(dataId);
                                    }
                                }

                                Object totalCount = responseMap.get("totalCount");
                                if (totalCount == null) {
                                    totalCount = responseMap.get("total");
                                }

                                if (totalCount instanceof Number) {
                                    int total = ((Number) totalCount).intValue();
                                    hasMore = pageNo * pageSize < total;
                                } else {
                                    hasMore = items.size() >= pageSize;
                                }
                                if (hasMore) pageNo++;
                            }
                        } else {
                            hasMore = false;
                        }
                    } else {
                        hasMore = false;
                    }
                } catch (Exception e) {
                    logger.warn("Failed to get config list (page {}): {}", pageNo, e.getMessage());
                    hasMore = false;
                } finally {
                    if (connection != null) {
                        connection.disconnect();
                    }
                }
            }
        } catch (Exception e) {
            logger.error("Failed to get all config dataIds", e);
        }
        return dataIds;
    }

    public List<ApplicationTree> getApplicationTree() {
        List<ApplicationTree> treeList = new ArrayList<>();
        try {
            if (namingService == null) {
                logger.warn("Nacos NamingService not initialized");
                return treeList;
            }

            Map<String, ApplicationTree> applicationMap = new HashMap<>();
            List<String> serviceNames = getServiceNamesViaReflection();

            if (serviceNames == null || serviceNames.isEmpty()) {
                logger.info("Cannot auto-discover services, returning empty tree");
                return treeList;
            }

            for (String serviceName : serviceNames) {
                try {
                    List<Instance> instances = namingService.getAllInstances(serviceName);
                    if (instances == null || instances.isEmpty()) continue;

                    Set<String> applications = instances.stream()
                            .map(instance -> {
                                Map<String, String> metadata = instance.getMetadata();
                                return metadata != null ? metadata.get("application") : null;
                            })
                            .filter(Objects::nonNull)
                            .collect(Collectors.toSet());

                    if (applications.isEmpty()) continue;

                    final String interfaceName;
                    if (serviceName.startsWith("providers:")) {
                        String[] parts = serviceName.split(":");
                        interfaceName = parts.length > 1 ? parts[1] : serviceName;
                    } else {
                        interfaceName = serviceName;
                    }

                    for (String application : applications) {
                        ApplicationTree appTree = applicationMap.computeIfAbsent(application, ApplicationTree::new);

                        ApplicationTree.InterfaceNode interfaceNode = appTree.getInterfaces().stream()
                                .filter(node -> interfaceName.equals(node.getInterfaceName()))
                                .findFirst().orElse(null);

                        if (interfaceNode == null) {
                            interfaceNode = new ApplicationTree.InterfaceNode(interfaceName);
                            appTree.getInterfaces().add(interfaceNode);
                        }

                        Map<String, Object> metadata = getServiceMetadata(interfaceName, application);
                        populateMethods(interfaceNode, metadata);
                    }
                } catch (Exception e) {
                    logger.warn("Error processing service {}: {}", serviceName, e.getMessage());
                }
            }

            treeList = new ArrayList<>(applicationMap.values());
        } catch (Exception e) {
            logger.error("Failed to get application tree", e);
        }
        return treeList;
    }

    public ApplicationTree getApplicationTreeByApplication(String application) {
        ApplicationTree appTree = new ApplicationTree(application);
        try {
            List<String> interfaceNames = listInterfaceByProvider(application);

            if (interfaceNames != null && !interfaceNames.isEmpty()) {
                for (String interfaceName : interfaceNames) {
                    try {
                        ApplicationTree.InterfaceNode interfaceNode = new ApplicationTree.InterfaceNode(interfaceName);
                        Map<String, Object> metadata = getServiceMetadata(interfaceName, application);
                        populateMethods(interfaceNode, metadata);
                        appTree.getInterfaces().add(interfaceNode);
                    } catch (Exception e) {
                        logger.error("Error processing interface {}: {}", interfaceName, e.getMessage());
                        appTree.getInterfaces().add(new ApplicationTree.InterfaceNode(interfaceName));
                    }
                }
                return appTree;
            }

            // Fallback: Open API
            List<String> apiInterfaces = getInterfacesByApplicationViaOpenAPI(application);
            if (apiInterfaces != null && !apiInterfaces.isEmpty()) {
                Set<String> processed = new HashSet<>();
                for (String interfaceName : apiInterfaces) {
                    if (processed.contains(interfaceName)) continue;
                    processed.add(interfaceName);

                    ApplicationTree.InterfaceNode interfaceNode = new ApplicationTree.InterfaceNode(interfaceName);
                    Map<String, Object> metadata = getServiceMetadata(interfaceName, application);
                    populateMethods(interfaceNode, metadata);
                    appTree.getInterfaces().add(interfaceNode);
                }
            }
        } catch (Exception e) {
            logger.error("Failed to get application tree for {}", application, e);
        }
        return appTree;
    }

    public List<ApplicationTree> getApplicationTreeByApplications(List<String> applications, Map<String, List<String>> applicationInterfaces) {
        List<ApplicationTree> treeList = new ArrayList<>();
        try {
            for (String application : applications) {
                ApplicationTree appTree = new ApplicationTree(application);
                List<String> interfaces = applicationInterfaces.get(application);
                if (interfaces == null || interfaces.isEmpty()) continue;

                for (String interfaceName : interfaces) {
                    ApplicationTree.InterfaceNode interfaceNode = new ApplicationTree.InterfaceNode(interfaceName);
                    Map<String, Object> metadata = getServiceMetadata(interfaceName, application);
                    populateMethods(interfaceNode, metadata);
                    appTree.getInterfaces().add(interfaceNode);
                }
                treeList.add(appTree);
            }
        } catch (Exception e) {
            logger.error("Failed to build application tree from lists", e);
        }
        return treeList;
    }

    public Map<String, Object> generateSwaggerSpec(String application) {
        List<ApplicationTree> treeList;
        if (application != null && !application.trim().isEmpty()) {
            ApplicationTree tree = getApplicationTreeByApplication(application);
            treeList = new ArrayList<>();
            treeList.add(tree);
        } else {
            treeList = getApplicationTree();
        }

        Map<String, Object> spec = new LinkedHashMap<>();
        spec.put("swagger", "2.0");

        Map<String, Object> info = new LinkedHashMap<>();
        info.put("title", (application != null ? application : "Dubbo") + " Dubbo Service");
        info.put("description", "Auto generated from Nacos metadata");
        info.put("version", "1.0.0");
        info.put("generatedAt", Instant.now().toString());
        spec.put("info", info);
        spec.put("paths", new LinkedHashMap<>());
        spec.put("tags", Collections.singletonList(Collections.singletonMap("name", "dubbo-services")));

        List<Map<String, Object>> dubboServices = new ArrayList<>();
        Map<String, Object> typeDefinitions = new LinkedHashMap<>();

        for (ApplicationTree tree : treeList) {
            if (tree == null || tree.getInterfaces() == null || tree.getInterfaces().isEmpty()) continue;

            Map<String, Object> service = new LinkedHashMap<>();
            service.put("application", tree.getApplication());
            List<Map<String, Object>> interfaceList = new ArrayList<>();
            service.put("interfaces", interfaceList);

            for (ApplicationTree.InterfaceNode interfaceNode : tree.getInterfaces()) {
                Map<String, Object> interfaceEntry = new LinkedHashMap<>();
                interfaceEntry.put("interfaceName", interfaceNode.getInterfaceName());

                Map<String, Object> metadata = getServiceMetadata(interfaceNode.getInterfaceName(), tree.getApplication());
                mergeTypeDefinitions(typeDefinitions, metadata);

                List<Map<String, Object>> methodList = new ArrayList<>();
                interfaceEntry.put("methods", methodList);

                if (interfaceNode.getMethods() != null) {
                    for (ApplicationTree.MethodNode methodNode : interfaceNode.getMethods()) {
                        Map<String, Object> methodEntry = new LinkedHashMap<>();
                        methodEntry.put("methodName", methodNode.getMethodName());
                        methodEntry.put("returnType", methodNode.getReturnType());
                        methodEntry.put("returnSchema", createSchemaRef(methodNode.getReturnType(), typeDefinitions));

                        List<Map<String, Object>> parameterSchemas = new ArrayList<>();
                        if (methodNode.getParameterTypes() != null) {
                            for (String paramType : methodNode.getParameterTypes()) {
                                Map<String, Object> paramSchema = new LinkedHashMap<>();
                                paramSchema.put("type", paramType);
                                paramSchema.put("schema", createSchemaRef(paramType, typeDefinitions));
                                parameterSchemas.add(paramSchema);
                            }
                        }
                        methodEntry.put("parameters", parameterSchemas);
                        methodList.add(methodEntry);
                    }
                }
                interfaceList.add(interfaceEntry);
            }
            dubboServices.add(service);
        }

        spec.put("x-dubbo-services", dubboServices);
        spec.put("x-dubbo-definitions", typeDefinitions);
        return spec;
    }

    private void populateMethods(ApplicationTree.InterfaceNode interfaceNode, Map<String, Object> metadata) {
        if (metadata != null && metadata.containsKey("methods")) {
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> methods = (List<Map<String, Object>>) metadata.get("methods");
            if (methods != null) {
                for (Map<String, Object> method : methods) {
                    String methodName = (String) method.get("name");
                    if (methodName != null) {
                        ApplicationTree.MethodNode methodNode = new ApplicationTree.MethodNode(methodName);
                        methodNode.setReturnType((String) method.get("returnType"));
                        @SuppressWarnings("unchecked")
                        List<String> parameterTypes = (List<String>) method.get("parameterTypes");
                        if (parameterTypes != null) {
                            methodNode.setParameterTypes(parameterTypes);
                        }
                        interfaceNode.getMethods().add(methodNode);
                    }
                }
            }
        }
    }

    private List<String> getServiceNamesViaReflection() {
        List<String> serviceNames = new ArrayList<>();
        try {
            Method method = namingService.getClass().getMethod("getServicesOfServer", int.class, int.class, String.class);
            Object result = method.invoke(namingService, 1, Integer.MAX_VALUE, "");
            if (result != null) {
                try {
                    Field dataField = result.getClass().getField("data");
                    Object data = dataField.get(result);
                    if (data instanceof List) {
                        serviceNames = (List<String>) data;
                    }
                } catch (NoSuchFieldException e) {
                    if (result instanceof List) {
                        serviceNames = (List<String>) result;
                    }
                }
            }
        } catch (Exception e) {
            logger.debug("Failed to get services via reflection: {}", e.getMessage());
        }
        return serviceNames;
    }

    private List<String> getInterfacesByApplicationViaOpenAPI(String application) {
        List<String> interfaceNames = new ArrayList<>();
        try {
            String serverAddr = extractServerAddr(nacosAddress);
            String baseUrl = "http://" + serverAddr + "/nacos/v1/cs/configs";
            String suffix = PROVIDER_BIZ_SPLIT + application;

            int pageNo = 1;
            int pageSize = 100;
            boolean hasMore = true;

            while (hasMore) {
                HttpURLConnection connection = null;
                try {
                    String url = baseUrl + "?search=accurate&dataId=&group=" + DUBBO_GROUP
                            + "&pageNo=" + pageNo + "&pageSize=" + pageSize;

                    connection = openHttpConnection(url);
                    int responseCode = connection.getResponseCode();

                    if (responseCode == 200) {
                        String responseBody = readResponse(connection);
                        @SuppressWarnings("unchecked")
                        Map<String, Object> responseMap = objectMapper.readValue(responseBody, Map.class);

                        Object pageItems = responseMap.get("pageItems");
                        if (pageItems == null) {
                            pageItems = responseMap.getOrDefault("data", responseMap.get("list"));
                        }

                        if (pageItems instanceof List) {
                            @SuppressWarnings("unchecked")
                            List<Map<String, Object>> items = (List<Map<String, Object>>) pageItems;

                            if (items.isEmpty()) {
                                hasMore = false;
                            } else {
                                for (Map<String, Object> item : items) {
                                    String dataId = (String) item.get("dataId");
                                    if (dataId != null && dataId.endsWith(suffix)) {
                                        String iface = extractInterfaceName(dataId, true);
                                        if (StringUtils.isNotBlank(iface) && !interfaceNames.contains(iface)) {
                                            interfaceNames.add(iface);
                                        }
                                    }
                                }

                                Object totalCount = responseMap.get("totalCount");
                                if (totalCount == null) totalCount = responseMap.get("total");

                                if (totalCount instanceof Number) {
                                    hasMore = pageNo * pageSize < ((Number) totalCount).intValue();
                                } else {
                                    hasMore = items.size() >= pageSize;
                                }
                                if (hasMore) pageNo++;
                            }
                        } else {
                            hasMore = false;
                        }
                    } else {
                        hasMore = false;
                    }
                } catch (Exception e) {
                    logger.warn("Failed to get config via Open API (page {}): {}", pageNo, e.getMessage());
                    hasMore = false;
                } finally {
                    if (connection != null) {
                        connection.disconnect();
                    }
                }
            }
        } catch (Exception e) {
            logger.warn("Failed to get interfaces by Open API: {}", e.getMessage());
        }
        return interfaceNames;
    }

    private void mergeTypeDefinitions(Map<String, Object> definitions, Map<String, Object> metadata) {
        if (metadata == null || !metadata.containsKey("types")) return;

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> types = (List<Map<String, Object>>) metadata.get("types");
        if (types == null) return;

        for (Map<String, Object> typeInfo : types) {
            String typeName = (String) typeInfo.get("type");
            if (typeName == null || typeName.trim().isEmpty() || definitions.containsKey(typeName)) continue;
            definitions.put(typeName, convertTypeInfoToSchema(typeInfo));
        }
    }

    private Map<String, Object> convertTypeInfoToSchema(Map<String, Object> typeInfo) {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("originalType", typeInfo.get("type"));

        @SuppressWarnings("unchecked")
        Map<String, String> properties = (Map<String, String>) typeInfo.get("properties");
        if (properties != null && !properties.isEmpty()) {
            Map<String, Object> propsSchema = new LinkedHashMap<>();
            for (Map.Entry<String, String> entry : properties.entrySet()) {
                Map<String, Object> propertySchema = new LinkedHashMap<>();
                propertySchema.put("type", entry.getValue());
                propertySchema.put("schema", createSchemaRef(entry.getValue(), null));
                propsSchema.put(entry.getKey(), propertySchema);
            }
            schema.put("type", "object");
            schema.put("properties", propsSchema);
        } else if (typeInfo.containsKey("items")) {
            schema.put("type", "array");
            schema.put("items", typeInfo.get("items"));
        } else {
            schema.put("type", typeInfo.getOrDefault("type", "object"));
        }

        if (typeInfo.containsKey("enums")) {
            schema.put("enum", typeInfo.get("enums"));
        }
        return schema;
    }

    private String createSchemaRef(String typeName, Map<String, Object> definitions) {
        if (typeName == null || typeName.trim().isEmpty()) return null;
        if (isPrimitiveType(typeName)) return null;
        if (definitions == null || definitions.containsKey(typeName)) {
            return "#/x-dubbo-definitions/" + typeName;
        }
        return null;
    }

    private static final Set<String> PRIMITIVE_TYPES = new HashSet<>(
            Arrays.asList("int", "long", "boolean", "double", "float", "short", "byte", "char"));

    private boolean isPrimitiveType(String typeName) {
        if (typeName == null) return true;
        return typeName.startsWith("java.lang.") ||
                typeName.startsWith("java.util.") ||
                typeName.endsWith("[]") ||
                PRIMITIVE_TYPES.contains(typeName);
    }

    private HttpURLConnection openHttpConnection(String urlStr) throws Exception {
        URL url = new URL(urlStr);
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        connection.setRequestMethod("GET");
        connection.setRequestProperty("Accept", "application/json");
        connection.setConnectTimeout(5000);
        connection.setReadTimeout(10000);

        if (username != null && password != null) {
            String auth = username + ":" + password;
            String encodedAuth = Base64.getEncoder().encodeToString(auth.getBytes());
            connection.setRequestProperty("Authorization", "Basic " + encodedAuth);
        }
        return connection;
    }

    private String readResponse(HttpURLConnection connection) throws Exception {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(connection.getInputStream()))) {
            StringBuilder response = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                response.append(line);
            }
            return response.toString();
        }
    }
}
