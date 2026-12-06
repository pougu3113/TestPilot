package com.testpilot.engine;

import com.testpilot.dto.ApiRequest;
import com.testpilot.dto.TestCase;
import com.testpilot.dto.TestCase.Binding;
import tools.jackson.core.JsonPointer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

public final class RequestBindings {
    private RequestBindings() {}

    public static void validate(TestCase testCase, List<String> dependencies, Map<String, TestCase> earlier) {
        if (testCase.exports() != null) {
            if (testCase.exports().size() > 12) {
                throw new IllegalArgumentException("用例最多声明 12 个输出变量");
            }
            testCase.exports().forEach((name, export) -> {
                if (name == null || !name.matches("[A-Za-z][A-Za-z0-9_]{0,63}") || export == null
                        || !pointer(export.pointer())) {
                    throw new IllegalArgumentException("输出变量名称或 JSON Pointer 无效");
                }
            });
        }
        if (testCase.bindings() == null) {
            return;
        }
        var destinations = new HashSet<List<String>>();
        for (var binding : testCase.bindings()) {
            if (binding == null || binding.fromCase() == null || binding.variable() == null
                    || !dependencies.contains(binding.fromCase()) || binding.destination() == null) {
                throw new IllegalArgumentException("变量来源必须是 dependsOn 中的直接前置用例");
            }
            var producer = earlier.get(binding.fromCase());
            var export = producer == null || producer.exports() == null ? null : producer.exports().get(binding.variable());
            boolean bearer = binding.destination() == TestCase.Destination.BEARER;
            if (export == null || bearer != export.secret()) {
                throw new IllegalArgumentException("变量不存在，或变量类型与 Bearer 目标不匹配");
            }
            String target = bearer ? "" : binding.name();
            if (!bearer && (target == null || target.isBlank()
                    || binding.destination() == TestCase.Destination.BODY && !pointer(target))) {
                throw new IllegalArgumentException("变量目标名称或 JSON Pointer 无效");
            }
            if (!destinations.add(List.of(binding.destination().name(), target))) {
                throw new IllegalArgumentException("不能重复绑定同一请求位置");
            }
        }
    }

    private static boolean pointer(String value) {
        return value != null && value.length() <= 256 && value.matches("/(?:[^~]|~[01])*");
    }

    public static BoundRequest apply(TestCase testCase, Function<Binding, JsonNode> values) {
        ApiRequest request = testCase.request();
        if (testCase.bindings() == null || testCase.bindings().isEmpty()) {
            return new BoundRequest(request, null);
        }
        var path = request.pathParams() == null ? new LinkedHashMap<String, String>()
                : new LinkedHashMap<>(request.pathParams());
        var query = request.queryParams() == null ? new LinkedHashMap<String, String>()
                : new LinkedHashMap<>(request.queryParams());
        JsonNode body = null;
        String bearer = null;
        for (var binding : testCase.bindings()) {
            var value = values.apply(binding);
            switch (binding.destination()) {
                case PATH -> path.put(binding.name(), scalarText(value));
                case QUERY -> query.put(binding.name(), scalarText(value));
                case BEARER -> bearer = scalarText(value);
                case BODY -> {
                    if (body == null) {
                        body = request.body() == null ? JsonMapper.shared().createObjectNode()
                                : JsonMapper.shared().reader()
                                    .with(tools.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                                    .readTree(request.body());
                    }
                    var target = JsonPointer.compile(binding.name());
                    var parent = body.at(target.head());
                    if (parent instanceof ObjectNode object) {
                        object.set(target.last().getMatchingProperty(), value);
                    } else if (parent instanceof ArrayNode array && target.last().getMatchingIndex() >= 0
                            && target.last().getMatchingIndex() < array.size()) {
                        array.set(target.last().getMatchingIndex(), value);
                    } else {
                        throw new IllegalArgumentException("请求体绑定位置不存在或无法写入: " + binding.name());
                    }
                }
            }
        }
        return new BoundRequest(new ApiRequest(request.operationId(), path, query, request.headers(),
                body == null ? request.body() : body.toString()), bearer);
    }

    private static String scalarText(JsonNode value) {
        if (value.isNull()) {
            throw new IllegalArgumentException("路径、查询和 Bearer 绑定需要非 null 值");
        }
        return value.asText();
    }

    public record BoundRequest(ApiRequest request, String bearer) {}
}
