package com.testpilot.openapi;

import io.swagger.v3.core.util.Yaml;
import io.swagger.v3.parser.OpenAPIV3Parser;
import io.swagger.v3.parser.core.models.ParseOptions;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

@Component
public class OpenApiParser {
    public List<ApiDefinition> parse(String document) {
        return registry(document).listApis();
    }

    public ApiRegistry registry(String document) {
        if (document == null || document.isBlank() || document.length() > 1_000_000) {
            throw new IllegalArgumentException("OpenAPI 文档为空或超过大小上限");
        }
        String json;
        try {
            var reader = Yaml.mapper().reader()
                    .with(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
                    .with(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
            json = reader.readTree(document).toString();
        } catch (Exception e) {
            throw new IllegalArgumentException("OpenAPI JSON/YAML 格式错误", e);
        }
        var source = JsonMapper.shared().readTree(json);
        if (!source.path("openapi").asText().matches("3\\.[01]\\.\\d+")) {
            throw new IllegalArgumentException("仅支持 OpenAPI 3.0 和 3.1 文档");
        }
        for (var reference : source.findValues("$ref")) {
            String pointer = reference.asText();
            if (!pointer.startsWith("#/") || source.at(pointer.substring(1)).isMissingNode()) {
                throw new IllegalArgumentException("仅支持文档内有效的 JSON Pointer 引用");
            }
        }
        for (String keyword : List.of("$id", "$schema", "$dynamicRef", "$recursiveRef", "jsonSchemaDialect")) {
            if (!source.findValues(keyword).isEmpty()) {
                throw new IllegalArgumentException("暂不支持 " + keyword);
            }
        }

        var options = new ParseOptions();
        options.setResolve(false);
        var openApi = new OpenAPIV3Parser().readContents(json, null, options).getOpenAPI();
        if (openApi == null || openApi.getPaths() == null) {
            throw new IllegalArgumentException("OpenAPI 文档解析失败");
        }

        List<ApiDefinition> definitions = new ArrayList<>();
        var ids = new HashSet<String>();
        openApi.getPaths().forEach((path, item) -> item.readOperationsMap().forEach((method, operation) -> {
            String id = operation.getOperationId();
            if (id == null || id.isBlank()) {
                id = method.name() + ":" + path;
            }
            if (!ids.add(id)) {
                throw new IllegalArgumentException("接口标识重复: " + id);
            }
            definitions.add(new ApiDefinition(id, method.name(), path, operation.getSummary(), operation));
        }));
        if (definitions.isEmpty()) {
            throw new IllegalArgumentException("OpenAPI 文档没有可测试的操作");
        }
        return new ApiRegistry(definitions, source);
    }
}
