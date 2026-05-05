package com.vanguard.utility.app.utils;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.*;

@Component
public class DubboParameterExampleGenerator {

    private static final Logger logger = LoggerFactory.getLogger(DubboParameterExampleGenerator.class);
    private final ObjectMapper objectMapper = new ObjectMapper();

    public Map<String, Object> generateParameterExample(Map<String, Object> schema, String methodName) {
        try {
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> methods = (List<Map<String, Object>>) schema.get("methods");
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> types = (List<Map<String, Object>>) schema.get("types");

            if (methods == null || types == null) {
                logger.warn("Schema missing methods or types");
                return new HashMap<>();
            }

            Map<String, Object> targetMethod = null;
            for (Map<String, Object> method : methods) {
                if (methodName.equals(method.get("name"))) {
                    targetMethod = method;
                    break;
                }
            }

            if (targetMethod == null) {
                logger.warn("Method not found: {}", methodName);
                return new HashMap<>();
            }

            @SuppressWarnings("unchecked")
            List<String> parameterTypes = (List<String>) targetMethod.get("parameterTypes");

            if (parameterTypes == null || parameterTypes.isEmpty()) {
                return new HashMap<>();
            }

            List<Object> parameterExamples = new ArrayList<>();
            for (String parameterType : parameterTypes) {
                Object example = generateTypeExample(parameterType, types);
                parameterExamples.add(example);
            }

            Map<String, Object> result = new HashMap<>();
            result.put("methodName", methodName);
            result.put("parameterTypes", parameterTypes);
            result.put("parameterExamples", parameterExamples);
            result.put("exampleJson", objectMapper.writeValueAsString(parameterExamples));

            return result;
        } catch (Exception e) {
            logger.error("Failed to generate parameter example: {}", e.getMessage(), e);
            return new HashMap<>();
        }
    }

    private Object generateTypeExample(String typeName, List<Map<String, Object>> types) {
        if (typeName.equals("java.lang.String")) {
            return "example_string";
        } else if (typeName.equals("java.lang.Integer") || typeName.equals("int")) {
            return 123;
        } else if (typeName.equals("java.lang.Long") || typeName.equals("long")) {
            return 123456L;
        } else if (typeName.equals("java.lang.Boolean") || typeName.equals("boolean")) {
            return true;
        } else if (typeName.equals("java.math.BigDecimal")) {
            return new BigDecimal("123.45");
        } else if (typeName.equals("java.lang.Double") || typeName.equals("double")) {
            return 123.45;
        } else if (typeName.equals("java.lang.Float") || typeName.equals("float")) {
            return 123.45f;
        }

        if (typeName.startsWith("java.util.List<") && typeName.endsWith(">")) {
            String elementType = typeName.substring("java.util.List<".length(), typeName.length() - 1);
            List<Object> list = new ArrayList<>();
            if (elementType.equals("java.lang.String")) {
                list.add("example_1");
                list.add("example_2");
            } else if (elementType.equals("java.lang.Integer")) {
                list.add(1);
                list.add(2);
            } else if (elementType.equals("java.lang.Long")) {
                list.add(1L);
                list.add(2L);
            } else {
                Object elementExample = generateTypeExample(elementType, types);
                list.add(elementExample);
            }
            return list;
        }

        if (typeName.startsWith("java.util.Map<") && typeName.endsWith(">")) {
            Map<String, Object> map = new HashMap<>();
            map.put("key1", "value1");
            map.put("key2", "value2");
            return map;
        }

        Map<String, Object> typeInfo = findTypeInfo(typeName, types);
        if (typeInfo != null) {
            return generateObjectExample(typeInfo, types);
        }

        return null;
    }

    private Map<String, Object> findTypeInfo(String typeName, List<Map<String, Object>> types) {
        for (Map<String, Object> type : types) {
            if (typeName.equals(type.get("type"))) {
                return type;
            }
        }
        return null;
    }

    private Map<String, Object> generateObjectExample(Map<String, Object> typeInfo, List<Map<String, Object>> types) {
        Map<String, Object> example = new HashMap<>();

        @SuppressWarnings("unchecked")
        Map<String, String> properties = (Map<String, String>) typeInfo.get("properties");

        if (properties != null) {
            for (Map.Entry<String, String> entry : properties.entrySet()) {
                String propertyName = entry.getKey();
                String propertyType = entry.getValue();
                Object propertyValue = generateTypeExample(propertyType, types);
                example.put(propertyName, propertyValue);
            }
        }

        return example;
    }

    public Map<String, Object> generateAllMethodExamples(Map<String, Object> schema) {
        try {
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> methods = (List<Map<String, Object>>) schema.get("methods");

            if (methods == null) {
                return new HashMap<>();
            }

            Map<String, Object> allExamples = new HashMap<>();
            for (Map<String, Object> method : methods) {
                String methodName = (String) method.get("name");
                Map<String, Object> methodExample = generateParameterExample(schema, methodName);
                allExamples.put(methodName, methodExample);
            }
            return allExamples;
        } catch (Exception e) {
            logger.error("Failed to generate all method examples: {}", e.getMessage(), e);
            return new HashMap<>();
        }
    }
}
