package com.testpilot.dto;

import java.util.Map;

public record ApiRequest(

        String operationId,

        Map<String, String> pathParams,

        Map<String, String> queryParams,

        Map<String, String> headers,

        String body

) {}