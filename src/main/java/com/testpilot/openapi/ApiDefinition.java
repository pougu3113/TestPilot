package com.testpilot.openapi;

import io.swagger.v3.oas.models.Operation;

public record ApiDefinition(

        String operationId,

        String method,

        String path,

        String description,

        Operation operation

) {}