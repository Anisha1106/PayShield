package com.payshield;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.util.List;

@JsonInclude(JsonInclude.Include.NON_NULL)
record ApiError(
        Instant timestamp,
        int status,
        String error,
        String message,
        List<String> details) {
}
