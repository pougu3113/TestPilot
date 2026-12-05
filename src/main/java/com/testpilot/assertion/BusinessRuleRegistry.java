package com.testpilot.assertion;

import com.testpilot.dto.TestCase;
import com.testpilot.openapi.ApiDefinition;
import com.testpilot.openapi.ApiRegistry;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class BusinessRuleRegistry {
    private final ApiRegistry apis;

    public BusinessRuleRegistry(ApiRegistry apis) {
        this.apis = apis;
    }

    public List<Rule> select(ApiDefinition api, TestCase testCase) {
        return select(api, testCase, true);
    }

    public List<Rule> select(ApiDefinition api, TestCase testCase, boolean checkCondition) {
        Map<String, JsonNode> rules = new LinkedHashMap<>();
        JsonNode configured = apis.operation(api).path("x-test-rules");
        if (!configured.isMissingNode() && !configured.isArray()) {
            throw new IllegalArgumentException("x-test-rules 必须是数组");
        }
        for (JsonNode rule : configured) {
            String id = rule.path("ruleId").asText();
            if (id.isBlank() || rules.putIfAbsent(id, rule) != null) {
                throw new IllegalArgumentException("x-test-rules 的 ruleId 为空或重复");
            }
        }

        var selected = new ArrayList<Rule>();
        if (testCase.businessRuleIds() == null) {
            return selected;
        }
        for (String id : testCase.businessRuleIds().stream().distinct().toList()) {
            JsonNode rule = rules.get(id);
            if (rule == null) {
                throw new IllegalArgumentException("接口没有声明业务规则: " + id);
            }
            JsonNode condition = rule.path("condition");
            if (!condition.isMissingNode() && !condition.isObject()) {
                throw new IllegalArgumentException("规则 condition 必须是请求 JSON 字段映射: " + id);
            }
            if (checkCondition && !condition.isEmpty()) {
                JsonNode actual = testCase.request().body() == null ? null
                        : JsonMapper.shared().readTree(testCase.request().body());
                if (actual == null || condition.propertyNames().stream()
                        .anyMatch(name -> !condition.path(name).equals(actual.path(name)))) {
                    throw new IllegalArgumentException("用例请求不满足规则条件: " + id);
                }
            }
            List<AssertionSpec> assertions = new ArrayList<>();
            JsonNode specs = rule.path("assertions");
            if (!specs.isArray() || specs.isEmpty()) {
                throw new IllegalArgumentException("业务规则缺少 assertions: " + id);
            }
            for (JsonNode spec : specs) {
                var type = AssertionType.valueOf(spec.path("type").asText());
                var jsonPath = spec.path("jsonPath").stringValue();
                var value = spec.has("expectedValue") ? spec.path("expectedValue").asText() : null;
                var limit = spec.path("thresholdMs");
                boolean valid = switch (type) {
                    case STATUS_EQUALS -> value != null && value.matches("[1-5]\\d{2}");
                    case JSON_EQUALS, JSON_NOT_EQUALS -> validJsonPath(jsonPath) && value != null
                            && spec.path("expectedValue").isValueNode();
                    case JSON_EXISTS, JSON_NOT_NULL -> validJsonPath(jsonPath);
                    case RESPONSE_TIME_LT -> limit.isIntegralNumber() && limit.canConvertToLong() && limit.asLong() >= 0;
                };
                if (!valid) {
                    throw new IllegalArgumentException("业务断言配置无效: " + id + " / " + type);
                }
                assertions.add(new AssertionSpec(type, jsonPath, value, limit.isIntegralNumber() ? limit.asLong() : null));
            }
            selected.add(new Rule(id, List.copyOf(assertions)));
        }
        return List.copyOf(selected);
    }

    private static boolean validJsonPath(String path) {
        return path != null && path.matches("^\\$(?:\\.[A-Za-z_][A-Za-z0-9_]*|\\[\\d+])*$");
    }

    public record Rule(String id, List<AssertionSpec> assertions) {}
}
