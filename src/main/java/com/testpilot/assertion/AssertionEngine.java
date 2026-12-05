
package com.testpilot.assertion;

import com.testpilot.dto.HttpResult;
import com.jayway.jsonpath.JsonPath;
import com.jayway.jsonpath.PathNotFoundException;

import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

@Component
public class AssertionEngine {

    // 仅允许简单JSONPath，不允许复杂过滤表达式
    private static final Pattern SAFE_JSON_PATH =
            Pattern.compile(
                "^\\$(?:\\.[A-Za-z_][A-Za-z0-9_]*|\\[\\d+\\])*$"
            );

    /**
     * 执行一组断言
     */
    public AssertionReport assertAll(
            HttpResult response,
            List<AssertionSpec> specs
    ) {

        if (response == null) {
            throw new IllegalArgumentException("HTTP响应不能为空");
        }

        if (specs == null || specs.isEmpty()) {
            throw new IllegalArgumentException("断言规则不能为空");
        }

        // 逐条执行断言
        List<AssertionResult> results = specs.stream()
                .map(spec -> evaluate(response, spec))
                .toList();

        // 统计断言结果
        int passed = (int) results.stream()
                .filter(r -> r.status() == AssertionStatus.PASS)
                .count();

        int failed = (int) results.stream()
                .filter(r -> r.status() == AssertionStatus.FAIL)
                .count();

        int errors = (int) results.stream()
                .filter(r -> r.status() == AssertionStatus.ERROR)
                .count();

        // 确定最终结果
        AssertionStatus overallStatus;

        if (errors > 0) {
            overallStatus = AssertionStatus.ERROR;
        } else if (failed > 0) {
            overallStatus = AssertionStatus.FAIL;
        } else {
            overallStatus = AssertionStatus.PASS;
        }

        return new AssertionReport(
                results.size(),
                passed,
                failed,
                errors,
                overallStatus,
                results
        );
    }

    /**
     * 执行单条断言
     */
    private AssertionResult evaluate(
            HttpResult response,
            AssertionSpec spec
    ) {

        if (spec == null || spec.type() == null) {
            return result(
                    null, null, null, null,
                    AssertionStatus.ERROR,
                    "断言类型不能为空"
            );
        }

        try {

            return switch (spec.type()) {

                // HTTP状态码相等
                case STATUS_EQUALS -> {

                    int expected = Integer.parseInt(
                            requireValue(spec.expectedValue())
                    );

                    int actual = response.statusCode();

                    boolean success = actual == expected;

                    yield result(
                            spec.type(),
                            "httpStatus",
                            String.valueOf(expected),
                            String.valueOf(actual),
                            success ? AssertionStatus.PASS
                                    : AssertionStatus.FAIL,
                            success ? "HTTP状态码符合预期"
                                    : "HTTP状态码不符合预期"
                    );
                }

                // JSON字段相等
                case JSON_EQUALS -> {

                    Object actual = readJsonPath(
                            response.body(),
                            spec.jsonPath()
                    );

                    String expected = requireValue(
                            spec.expectedValue()
                    );

                    boolean success = scalarEquals(
                            actual, expected
                    );

                    yield result(
                            spec.type(),
                            spec.jsonPath(),
                            expected,
                            String.valueOf(actual),
                            success ? AssertionStatus.PASS
                                    : AssertionStatus.FAIL,
                            success ? "JSON字段值符合预期"
                                    : "JSON字段值不符合预期"
                    );
                }

                // JSON字段不相等
                case JSON_NOT_EQUALS -> {

                    Object actual = readJsonPath(
                            response.body(),
                            spec.jsonPath()
                    );

                    String expected = requireValue(
                            spec.expectedValue()
                    );

                    boolean success = !scalarEquals(
                            actual, expected
                    );

                    yield result(
                            spec.type(),
                            spec.jsonPath(),
                            expected,
                            String.valueOf(actual),
                            success ? AssertionStatus.PASS
                                    : AssertionStatus.FAIL,
                            success ? "JSON字段值不等于预期值"
                                    : "JSON字段值意外等于预期值"
                    );
                }

                // JSON字段存在
                case JSON_EXISTS -> {

                    Object actual = readJsonPath(
                            response.body(),
                            spec.jsonPath()
                    );

                    yield result(
                            spec.type(),
                            spec.jsonPath(),
                            "EXISTS",
                            actual == null ? "null" : "EXISTS",
                            AssertionStatus.PASS,
                            "JSON字段存在"
                    );
                }

                // JSON字段不为空
                case JSON_NOT_NULL -> {

                    Object actual = readJsonPath(
                            response.body(),
                            spec.jsonPath()
                    );

                    boolean success = actual != null;

                    yield result(
                            spec.type(),
                            spec.jsonPath(),
                            "NOT_NULL",
                            String.valueOf(actual),
                            success ? AssertionStatus.PASS
                                    : AssertionStatus.FAIL,
                            success ? "JSON字段不为空"
                                    : "JSON字段为空"
                    );
                }

                // 响应时间小于指定阈值
                case RESPONSE_TIME_LT -> {

                    Long threshold = spec.thresholdMs();

                    if (threshold == null || threshold < 0) {
                        throw new IllegalArgumentException(
                                "响应时间阈值配置错误"
                        );
                    }

                    long actual = response.durationMs();

                    boolean success = actual < threshold;

                    yield result(
                            spec.type(),
                            "durationMs",
                            "< " + threshold,
                            String.valueOf(actual),
                            success ? AssertionStatus.PASS
                                    : AssertionStatus.FAIL,
                            success ? "响应时间符合预期"
                                    : "响应时间超过阈值"
                    );
                }
            };

        } catch (PathNotFoundException e) {

            return result(
                    spec.type(),
                    spec.jsonPath(),
                    spec.expectedValue(),
                    "<missing>",
                    AssertionStatus.FAIL,
                    "JSONPath对应的字段不存在"
            );

        } catch (Exception e) {

            return result(
                    spec.type(),
                    spec.jsonPath(),
                    spec.expectedValue(),
                    null,
                    AssertionStatus.ERROR,
                    e.getClass().getSimpleName()
            );
        }
    }

    /**
     * 读取JSONPath
     */
    private Object readJsonPath(
            String body,
            String jsonPath
    ) {

        if (body == null || body.isBlank()) {
            throw new IllegalArgumentException("响应体为空");
        }

        if (jsonPath == null
                || !SAFE_JSON_PATH.matcher(jsonPath).matches()) {

            throw new IllegalArgumentException(
                    "JSONPath格式不合法"
            );
        }

        return JsonPath.parse(body).read(jsonPath);
    }

    /**
     * 比较JSON标量值
     */
    private boolean scalarEquals(
            Object actual,
            String expected
    ) {

        if (actual == null) {
            return "null".equals(expected);
        }

        if (actual instanceof Number number) {

            try {

                return new BigDecimal(number.toString())
                        .compareTo(new BigDecimal(expected)) == 0;

            } catch (NumberFormatException e) {

                throw new IllegalArgumentException(
                        "数字类型的预期值格式错误"
                );
            }
        }

        if (actual instanceof Map<?, ?>
                || actual instanceof List<?>) {

            throw new IllegalArgumentException(
                    "当前JSON_EQUALS仅支持标量字段"
            );
        }

        return String.valueOf(actual).equals(expected);
    }

    private String requireValue(String value) {

        if (value == null) {
            throw new IllegalArgumentException(
                    "预期值尚未配置"
            );
        }

        return value;
    }

    private AssertionResult result(
            AssertionType type,
            String target,
            String expected,
            String actual,
            AssertionStatus status,
            String message
    ) {

        return new AssertionResult(
                type,
                target,
                expected,
                actual,
                status,
                message
        );
    }
}
