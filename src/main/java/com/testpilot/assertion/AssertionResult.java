package com.testpilot.assertion;

public record AssertionResult(

        AssertionType type,

        String target,

        String expected,

        String actual,

        AssertionStatus status,

        String message

) {}