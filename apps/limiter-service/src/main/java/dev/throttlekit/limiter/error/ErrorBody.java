package dev.throttlekit.limiter.error;

import com.fasterxml.jackson.annotation.JsonInclude;

/** The one error shape every endpoint returns (packages/contracts/openapi.yaml → Error). */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ErrorBody(String error, String message, String requestId) {}
