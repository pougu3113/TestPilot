package com.testpilot.assertion;

import java.util.List;

public record AssertionReport(

        int total,

        int passed,

        int failed,

        int errors,

        AssertionStatus overallStatus,

        List<AssertionResult> results

) {}