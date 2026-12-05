package com.testpilot.engine;

import com.testpilot.dto.HttpResult;
import com.testpilot.dto.TestCase;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.HashMap;
import java.util.Map;

public final class TaskContext {
    private final Map<String, Map<String, JsonNode>> outputs = new HashMap<>();

    public void capture(TestCase testCase, HttpResult response) {
        if (testCase.exports() == null || testCase.exports().isEmpty()) {
            return;
        }
        if (response.body() == null || response.body().length() > 1_000_000) {
            throw new IllegalArgumentException("无法从响应提取变量");
        }
        var root = JsonMapper.shared().reader()
                .with(tools.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .readTree(response.body());
        Map<String, JsonNode> extracted = new HashMap<>();
        testCase.exports().forEach((name, export) -> {
            JsonNode value = root.at(export.pointer());
            if (value.isMissingNode() || value.isObject() || value.isArray() || value.toString().length() > 4_096) {
                throw new IllegalArgumentException("变量缺失、不是标量或超过大小上限: " + name);
            }
            if (export.secret() && (!value.isString() || !value.asText().matches("[A-Za-z0-9._~+/=-]+"))) {
                throw new IllegalArgumentException("敏感变量不是有效的 Bearer 字符串: " + name);
            }
            extracted.put(name, value);
        });
        outputs.put(testCase.caseId(), Map.copyOf(extracted));
    }

    public JsonNode require(String caseId, String name) {
        var value = outputs.getOrDefault(caseId, Map.of()).get(name);
        if (value == null) {
            throw new IllegalArgumentException("缺少运行时变量: " + caseId + "/" + name);
        }
        return value;
    }

    public boolean contains(String caseId, String name) {
        return outputs.getOrDefault(caseId, Map.of()).containsKey(name);
    }
}
