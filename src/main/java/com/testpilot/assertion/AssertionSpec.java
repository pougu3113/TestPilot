package com.testpilot.assertion;

public record AssertionSpec(

        AssertionType type,

        String jsonPath,

        String expectedValue,

        Long thresholdMs

) {}