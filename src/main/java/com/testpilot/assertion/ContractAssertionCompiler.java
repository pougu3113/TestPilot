package com.testpilot.assertion;

import com.networknt.schema.Schema;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.dialect.Dialects;
import com.testpilot.dto.HttpResult;
import com.testpilot.dto.TestRunReport.Check;
import com.testpilot.openapi.ApiDefinition;
import com.testpilot.openapi.ApiRegistry;
import org.springframework.web.util.UriUtils;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public class ContractAssertionCompiler {
    private static final String DOCUMENT_URI = "https://testpilot.invalid/openapi";
    private final ApiRegistry registry;
    private final SchemaRegistry schemas;

    public ContractAssertionCompiler(ApiRegistry registry) {
        this.registry = registry;
        var version = registry.document().path("openapi").asText();
        this.schemas = SchemaRegistry.withDialect(version.startsWith("3.1.")
                ? Dialects.getOpenApi31() : Dialects.getOpenApi30(),
                builder -> builder.schemas(Map.of(DOCUMENT_URI, registry.document().toString())));
    }

    public Contract compile(ApiDefinition api, String expected) {
        JsonNode responses = registry.operation(api).path("responses");
        if (!responses.isObject() || responses.isEmpty()) {
            throw new IllegalArgumentException("接口缺少 responses: " + api.operationId());
        }
        Map<String, Map<String, Schema>> declared = new LinkedHashMap<>();
        for (String code : responses.propertyNames()) {
            if (!"default".equals(code) && !code.matches("[1-5](?:\\d{2}|XX)")) {
                throw new IllegalArgumentException("无效的响应状态定义: " + code);
            }
            String pointer = registry.resolvePointer(responses.path(code),
                    registry.operationPointer(api) + "/responses/" + code);
            JsonNode content = registry.document().at(pointer).path("content");
            Map<String, Schema> mediaSchemas = new LinkedHashMap<>();
            for (String mediaType : content.propertyNames()) {
                String mediaKey = mediaType.toLowerCase(Locale.ROOT);
                JsonNode schema = content.path(mediaType).path("schema");
                Schema compiled = null;
                if (isJson(mediaKey) && !schema.isMissingNode()) {
                    String location = pointer + "/content/" + ApiRegistry.pointerPart(mediaType) + "/schema";
                    compiled = schemas.getSchema(SchemaLocation.of(DOCUMENT_URI + "#"
                            + UriUtils.encodeFragment(location, StandardCharsets.UTF_8)));
                }
                mediaSchemas.put(mediaKey, compiled);
            }
            declared.put(code, mediaSchemas);
        }
        if (expected != null && !expected.isBlank()
                && (!expected.matches("[1-5](?:\\d{2}|XX)") || !declared.containsKey(expected))) {
            throw new IllegalArgumentException("expectedResponse 必须是显式声明的状态码或状态范围: " + expected);
        }
        return new Contract(expected, declared);
    }

    private static boolean isJson(String type) {
        return type.equals("application/json") || type.endsWith("+json");
    }

    public record Contract(String expected, Map<String, Map<String, Schema>> responses) {
        public List<Check> evaluate(HttpResult response) {
            var checks = new ArrayList<Check>();
            String status = Integer.toString(response.statusCode());
            String range = status.charAt(0) + "XX";
            var media = responses.get(status);
            if (media == null) {
                media = responses.getOrDefault(range, responses.get("default"));
            }
            checks.add(new Check("contract", "HTTP status", media != null,
                    "实际 " + status + "，检查 OpenAPI responses"));
            if (expected != null && !expected.isBlank()) {
                checks.add(new Check("contract", "Expected HTTP status",
                        expected.equals(status) || expected.equals(range), "预期 " + expected + "，实际 " + status));
            }
            if (media == null || media.isEmpty()) {
                return checks;
            }

            String type = response.contentType() == null ? ""
                    : response.contentType().split(";", 2)[0].strip().toLowerCase(Locale.ROOT);
            String family = type.contains("/") ? type.substring(0, type.indexOf('/')) + "/*" : "";
            String match = media.containsKey(type) ? type
                    : media.containsKey(family) ? family : media.containsKey("*/*") ? "*/*" : null;
            checks.add(new Check("contract", "Content-Type", match != null,
                    "预期 " + media.keySet() + "，实际 " + (type.isEmpty() ? "<缺失>" : type)));
            if (match == null || media.get(match) == null) {
                return checks;
            }

            JsonNode body;
            try {
                body = JsonMapper.shared().reader()
                        .with(tools.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                        .readTree(response.body());
                if (body == null || body.isMissingNode()) {
                    throw new IllegalArgumentException("Empty JSON");
                }
            } catch (tools.jackson.core.JacksonException | IllegalArgumentException error) {
                checks.add(new Check("contract", "Response schema", false, "响应体不是有效 JSON"));
                return checks;
            }
            var errors = media.get(match).validate(body,
                    config -> config.executionConfig(settings -> settings.writeOnly(true)));
            if (errors.isEmpty()) {
                checks.add(new Check("contract", "Response schema", true, "响应体符合 OpenAPI Schema"));
            } else {
                errors.stream().limit(20).forEach(error -> checks.add(new Check("contract",
                        "Response schema", false, error.getInstanceLocation() + " 不符合 " + error.getKeyword())));
            }
            return checks;
        }
    }
}
