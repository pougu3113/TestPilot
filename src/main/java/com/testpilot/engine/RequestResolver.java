package com.testpilot.engine;

import com.testpilot.assertion.BusinessRuleRegistry;
import com.testpilot.assertion.ContractAssertionCompiler;
import com.testpilot.dto.ApiRequest;
import com.testpilot.dto.TestCase;
import com.testpilot.dto.TestPlan;
import com.testpilot.openapi.ApiDefinition;
import com.testpilot.openapi.ApiRegistry;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriUtils;
import tools.jackson.databind.JsonNode;

import java.net.URI;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Component
public class RequestResolver {
    private static final Pattern PATH_PARAMETER = Pattern.compile("\\{([^{}]+)}");
    private static final Pattern ROUTE = Pattern.compile("/(?:[A-Za-z0-9._~/-]|\\{[A-Za-z0-9_.-]+})*");
    private static final Set<String> CONTROLLED_HEADERS = Set.of("authorization", "cookie", "host",
            "connection", "content-length", "content-type", "accept", "expect", "transfer-encoding",
            "upgrade", "proxy-authorization", "x-http-method-override", "x-method-override",
            "x-http-method", "x-original-url", "x-rewrite-url", "forwarded");

    private final URI origin;
    private final Set<String> allowedRoutes;
    private final String bearerToken;
    private final Set<URI> targets;

    public RequestResolver(
            String baseUrl, String allowedRoutes, String bearerToken) {
        this(baseUrl, allowedRoutes, bearerToken, "");
    }

    @Autowired
    public RequestResolver(
            @Value("${testpilot.target.base-url:http://localhost:8080}") String baseUrl,
            @Value("${testpilot.target.allowed-routes:}") String allowedRoutes,
            @Value("${testpilot.target.bearer-token:}") String bearerToken,
            @Value("${testpilot.target.additional-base-urls:}") String additionalBaseUrls) {
        this.origin = parseOrigin(baseUrl);
        var options = new LinkedHashSet<URI>();
        options.add(origin);
        Arrays.stream(additionalBaseUrls.split(",")).map(String::strip).filter(value -> !value.isEmpty())
                .map(RequestResolver::parseOrigin).forEach(options::add);
        this.targets = java.util.Collections.unmodifiableSet(options);
        this.allowedRoutes = Arrays.stream(allowedRoutes.split(",")).map(String::strip)
                .filter(route -> !route.isBlank()).collect(Collectors.toUnmodifiableSet());
        this.bearerToken = bearerToken;
    }

    private static URI parseOrigin(String value) {
        URI origin = URI.create(value);
        if (!Set.of("http", "https").contains(origin.getScheme() == null ? "" : origin.getScheme())
                || origin.getHost() == null || origin.getRawUserInfo() != null || origin.getRawQuery() != null
                || origin.getRawFragment() != null || !Set.of("", "/").contains(origin.getRawPath())) {
            throw new IllegalArgumentException("testpilot.target.base-url 必须是 HTTP(S) 源地址");
        }
        return origin.resolve("/");
    }

    public List<String> targetOptions() {
        return targets.stream().map(URI::toString).toList();
    }

    public URI target(String requested) {
        URI selected = requested == null || requested.isBlank() ? origin : parseOrigin(requested);
        if (!targets.contains(selected)) {
            throw new IllegalArgumentException("目标服务未在 TestPilot 后端配置");
        }
        return selected;
    }

    public boolean isAllowed(ApiDefinition api) {
        return allowedRoutes.contains(api.method() + " " + api.path());
    }

    public HttpRequest resolve(ApiRegistry registry, ApiDefinition api, ApiRequest request) {
        return resolve(registry, api, request, null);
    }

    public HttpRequest resolve(ApiRegistry registry, ApiDefinition api, ApiRequest request, String boundBearer) {
        return resolve(registry, api, request, boundBearer, origin);
    }

    public HttpRequest resolve(ApiRegistry registry, ApiDefinition api, ApiRequest request, String boundBearer, URI target) {
        if (!targets.contains(target)) {
            throw new IllegalArgumentException("目标服务未在 TestPilot 后端配置");
        }
        if (!isAllowed(api) || "TRACE".equals(api.method())) {
            throw new IllegalArgumentException("未配置此测试路由: " + api.operationId());
        }
        var path = map(request.pathParams());
        var query = map(request.queryParams());
        var headers = map(request.headers());
        if (!headers.isEmpty()) {
            headers.keySet().removeIf(name -> "Content-Type".equalsIgnoreCase(name) || "Accept".equalsIgnoreCase(name));
        }
        if (request.body() != null && request.body().length() > 65_536) {
            throw new IllegalArgumentException("JSON 请求体超过大小上限");
        }
        var parameters = registry.parameters(api);
        validateNames(path, parameters, "path");
        validateNames(query, parameters, "query");
        validateNames(headers, parameters, "header");

        String renderedPath = renderPath(api.path(), path);
        String queryString = query.entrySet().stream()
                .map(entry -> encodeQuery(entry.getKey()) + "=" + encodeQuery(entry.getValue()))
                .collect(Collectors.joining("&"));
        if (renderedPath.length() + queryString.length() > 8_192) {
            throw new IllegalArgumentException("请求路径和查询参数超过大小上限");
        }
        URI uri = target.resolve(renderedPath + (queryString.isEmpty() ? "" : "?" + queryString));

        JsonNode operation = registry.operation(api);
        String body = request.body();
        var requestBuilder = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(10))
                .header("Accept", "application/json, application/*+json");
        if (body != null) {
            var media = registry.resolve(operation.path("requestBody")).path("content");
            String contentType = media.has("application/json") ? "application/json" : media.propertyNames().stream()
                    .filter(name -> name.startsWith("application/") && name.endsWith("+json"))
                    .findFirst().orElseThrow(() -> new IllegalArgumentException("此接口未声明 JSON 请求体"));
            requestBuilder.header("Content-Type", contentType);
        }
        headers.forEach((name, value) -> {
            String lower = name.toLowerCase(Locale.ROOT);
            if (CONTROLLED_HEADERS.contains(lower) || lower.startsWith("x-forwarded-")
                    || lower.contains("token") || lower.contains("api-key") || lower.contains("apikey")) {
                throw new IllegalArgumentException("请求头由服务端管理: " + name);
            }
            requestBuilder.header(name, value);
        });

        if (boundBearer != null && (!usesBearer(registry, operation)
                || !boundBearer.matches("[A-Za-z0-9._~+/=-]{1,4096}"))) {
            throw new IllegalArgumentException("运行时 Bearer 仅能用于契约声明的 Bearer 接口");
        }
        String token = boundBearer == null ? (target.equals(origin) ? bearerToken : "") : boundBearer;
        if (!token.isBlank() && usesBearer(registry, operation)) {
            requestBuilder.header("Authorization", "Bearer " + token);
        }
        return requestBuilder.method(api.method(), body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(body)).build();
    }

    private static Map<String, String> map(Map<String, String> values) {
        return values == null ? Map.of() : new LinkedHashMap<>(values);
    }

    private static void validateNames(Map<String, String> values, Iterable<JsonNode> parameters, String location) {
        for (var entry : values.entrySet()) {
            boolean declared = false;
            for (JsonNode parameter : parameters) {
                String name = parameter.path("name").asText();
                if (location.equals(parameter.path("in").asText())
                        && ("header".equals(location) ? name.equalsIgnoreCase(entry.getKey())
                        : name.equals(entry.getKey()))) {
                    declared = true;
                    break;
                }
            }
            if (!declared || entry.getValue() == null) {
                throw new IllegalArgumentException("无效的 " + location + " 参数: " + entry.getKey());
            }
        }
    }

    private static String renderPath(String template, Map<String, String> path) {
        if (!ROUTE.matcher(template).matches() || template.contains("//")) {
            throw new IllegalArgumentException("OpenAPI 路径模板不受支持");
        }
        Matcher matcher = PATH_PARAMETER.matcher(template);
        String rendered = matcher.replaceAll(match -> {
            String value = path.get(match.group(1));
            if (value == null || !value.matches("[A-Za-z0-9._~-]+")) {
                throw new IllegalArgumentException("路径参数必须为 URL 安全的标量: " + match.group(1));
            }
            return Matcher.quoteReplacement(value);
        });
        if (Arrays.stream(rendered.split("/")).anyMatch(segment -> segment.equals(".") || segment.equals(".."))) {
            throw new IllegalArgumentException("路径不能包含相对路径段");
        }
        return rendered;
    }

    private static String encodeQuery(String value) {
        return UriUtils.encode(value, StandardCharsets.UTF_8);
    }

    private static boolean usesBearer(ApiRegistry registry, JsonNode operation) {
        JsonNode global = registry.document();
        JsonNode security = operation.has("security") ? operation.path("security") : global.path("security");
        for (JsonNode requirement : security) {
            for (String name : requirement.propertyNames()) {
                JsonNode scheme = registry.resolve(global.path("components").path("securitySchemes").path(name));
                if ("http".equals(scheme.path("type").asText())
                        && "bearer".equalsIgnoreCase(scheme.path("scheme").asText())) {
                    return true;
                }
            }
        }
        return false;
    }

    public List<PreparedCase> prepare(ApiRegistry apis, TestPlan plan, Set<String> selectedOperations) {
        return prepare(apis, plan, selectedOperations, target(null));
    }

    public List<PreparedCase> prepare(ApiRegistry apis, TestPlan plan, Set<String> selectedOperations, URI target) {
        if (plan == null || plan.testCases() == null || plan.testCases().size() > 20) {
            throw new IllegalArgumentException("请提供测试用例列表，每次最多执行 20 条");
        }
        var rules = new BusinessRuleRegistry(apis);
        var contracts = new ContractAssertionCompiler(apis);
        var earlier = new HashMap<String, TestCase>();
        var prepared = new ArrayList<PreparedCase>();
        for (TestCase item : plan.testCases()) {
            TestCase testCase = item == null ? new TestCase(null, "空用例", null, null, null, null, null) : item;
            prepared.add(new PreparedCase(testCase, apis, this, rules, contracts, target, selectedOperations,
                    Map.copyOf(earlier)));
            if (testCase.caseId() != null && !testCase.caseId().isBlank()) {
                earlier.putIfAbsent(testCase.caseId(), testCase);
            }
        }
        return List.copyOf(prepared);
    }

}
