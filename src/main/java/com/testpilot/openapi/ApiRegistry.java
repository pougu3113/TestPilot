package com.testpilot.openapi;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.MissingNode;

import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public class ApiRegistry {
    private final Map<String, ApiDefinition> apiMap;
    private final JsonNode document;

    public ApiRegistry(List<ApiDefinition> definitions) {
        this(definitions, MissingNode.getInstance());
    }

    ApiRegistry(List<ApiDefinition> definitions, JsonNode document) {
        Map<String, ApiDefinition> byId = new LinkedHashMap<>();
        for (ApiDefinition api : definitions) {
            if (byId.putIfAbsent(api.operationId(), api) != null) {
                throw new IllegalArgumentException("接口标识重复: " + api.operationId());
            }
        }
        this.apiMap = Collections.unmodifiableMap(byId);
        this.document = document;
    }

    public ApiDefinition getApi(String operationId) {
        ApiDefinition api = apiMap.get(operationId);
        if (api == null) {
            throw new IllegalArgumentException("接口不存在: " + operationId);
        }
        return api;
    }

    public List<ApiDefinition> listApis() {
        return List.copyOf(apiMap.values());
    }

    public JsonNode document() {
        return document;
    }

    public JsonNode operation(ApiDefinition api) {
        return document.at(operationPointer(api));
    }

    public String operationPointer(ApiDefinition api) {
        return "/paths/" + pointerPart(api.path()) + "/" + api.method().toLowerCase(Locale.ROOT);
    }

    public List<JsonNode> parameters(ApiDefinition api) {
        Map<List<String>, JsonNode> parameters = new LinkedHashMap<>();
        for (JsonNode list : List.of(document.path("paths").path(api.path()).path("parameters"),
                operation(api).path("parameters"))) {
            for (JsonNode value : list) {
                JsonNode parameter = resolve(value);
                parameters.put(List.of(parameter.path("in").asText(), parameter.path("name").asText()), parameter);
            }
        }
        return List.copyOf(parameters.values());
    }

    public JsonNode resolve(JsonNode node) {
        return node.has("$ref") ? document.at(resolvePointer(node, "")) : node;
    }

    public String resolvePointer(JsonNode node, String pointer) {
        var visited = new HashSet<String>();
        while (node.has("$ref")) {
            pointer = node.path("$ref").asText().substring(1);
            if (!visited.add(pointer)) {
                throw new IllegalArgumentException("OpenAPI 对象引用形成循环");
            }
            node = document.at(pointer);
        }
        return pointer;
    }

    public static String pointerPart(String value) {
        return value.replace("~", "~0").replace("/", "~1");
    }
}
