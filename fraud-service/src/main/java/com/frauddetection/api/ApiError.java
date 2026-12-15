package com.frauddetection.api;

import java.time.Instant;
import java.util.List;
import java.util.Map;

public record ApiError(
        String code,
        String message,
        String traceId,
        Instant timestamp,
        Map<String, List<String>> fieldErrors) {
}
