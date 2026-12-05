package com.testpilot;

import com.testpilot.assertion.*;
import com.testpilot.dto.HttpResult;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class AssertionEngineTest {

    private final AssertionEngine engine =
            new AssertionEngine();

    @Test
    void testAllPass() {

        HttpResult response = new HttpResult(
                200,
                """
                {
                    "code": 501,
                    "message": "用户名不存在",
                    "data": null
                }
                """,
                35
        );

        List<AssertionSpec> specs = List.of(

                new AssertionSpec(
                        AssertionType.STATUS_EQUALS,
                        null,
                        "200",
                        null
                ),

                new AssertionSpec(
                        AssertionType.JSON_EQUALS,
                        "$.code",
                        "501",
                        null
                ),

                new AssertionSpec(
                        AssertionType.JSON_EXISTS,
                        "$.message",
                        null,
                        null
                ),

                new AssertionSpec(
                        AssertionType.RESPONSE_TIME_LT,
                        null,
                        null,
                        1000L
                )
        );

        AssertionReport report =
                engine.assertAll(response, specs);

        System.out.println(report);

        assertEquals(4, report.total());
        assertEquals(4, report.passed());
        assertEquals(0, report.failed());
        assertEquals(0, report.errors());

        assertEquals(
                AssertionStatus.PASS,
                report.overallStatus()
        );
    }

    @Test
    void testAssertionFail() {

        HttpResult response = new HttpResult(
                200,
                """
                {
                    "code": 501
                }
                """,
                35
        );

        List<AssertionSpec> specs = List.of(

                new AssertionSpec(
                        AssertionType.JSON_EQUALS,
                        "$.code",
                        "200",
                        null
                )
        );

        AssertionReport report =
                engine.assertAll(response, specs);

        assertEquals(
                AssertionStatus.FAIL,
                report.overallStatus()
        );

        assertEquals(1, report.failed());
    }

    @Test
    void testAssertionError() {

        HttpResult response = new HttpResult(
                200,
                "{invalid-json}",
                35
        );

        List<AssertionSpec> specs = List.of(

                new AssertionSpec(
                        AssertionType.JSON_EQUALS,
                        "$.code",
                        "501",
                        null
                )
        );

        AssertionReport report =
                engine.assertAll(response, specs);

        assertEquals(
                AssertionStatus.ERROR,
                report.overallStatus()
        );

        assertEquals(1, report.errors());
    }
}