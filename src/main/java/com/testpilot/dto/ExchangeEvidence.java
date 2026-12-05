package com.testpilot.dto;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.http.HttpRequest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public record ExchangeEvidence(Request request, Response response) {
    public record Request(String method, String origin, String path, String query, String contentType, Object body) {}
    public record Response(int status, String contentType, Object body) {}

    private static final Set<String> HEALTH = Set.of("UP", "DOWN", "UNKNOWN", "OUT_OF_SERVICE");

    public static Request request(HttpRequest request, String body) {
        var uri = request.uri();
        String query = uri.getRawQuery() == null ? null : String.join("&", Arrays.stream(uri.getRawQuery().split("&"))
                .map(item -> item.split("=", 2)[0] + "=[隐藏]").toList());
        return new Request(request.method(), uri.getScheme() + "://" + uri.getRawAuthority(), uri.getRawPath(), query,
                request.headers().firstValue("Content-Type").orElse(null), preview(body));
    }

    public static Response response(HttpResult response) {
        return new Response(response.statusCode(), response.contentType(), preview(response.body()));
    }

    private static Object preview(String body) {
        if (body == null || body.isBlank()) {
            return null;
        }
        if (body.length() > 65_536) {
            return "[正文超过预览上限]";
        }
        try {
            var tree = JsonMapper.shared().reader()
                    .with(tools.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(body);
            return redact(tree, "", 0, new int[]{120});
        } catch (tools.jackson.core.JacksonException error) {
            return "[非 JSON 正文已隐藏]";
        }
    }

    private static Object redact(JsonNode node, String name, int depth, int[] budget) {
        if (depth > 6 || budget[0]-- <= 0) {
            return "[已截断]";
        }
        if (name.toLowerCase(Locale.ROOT).matches(".*(token|password|passwd|secret|credential|cookie|auth|api.?key|pin).*")) {
            return "[已脱敏]";
        }
        if (node.isObject()) {
            Map<String, Object> fields = new LinkedHashMap<>();
            for (String field : node.propertyNames().stream().limit(24).toList()) {
                String label = field.matches("[A-Za-z_][A-Za-z0-9_.-]{0,63}") ? field : "字段 " + (fields.size() + 1);
                fields.put(label, redact(node.path(field), field, depth + 1, budget));
            }
            return fields;
        }
        if (node.isArray()) {
            var values = new ArrayList<>();
            node.values().stream().limit(12).forEach(value -> values.add(redact(value, name, depth + 1, budget)));
            return values;
        }
        if (node.isNull()) {
            return null;
        }
        if (node.isNumber()) {
            return node.numberValue();
        }
        if (node.isBoolean()) {
            return node.asBoolean();
        }
        return "status".equals(name) && HEALTH.contains(node.asText()) ? node.asText() : "[文本已脱敏]";
    }
}
