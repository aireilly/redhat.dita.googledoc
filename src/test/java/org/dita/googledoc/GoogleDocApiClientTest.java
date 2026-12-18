package org.dita.googledoc;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class GoogleDocApiClientTest {

    @Test
    void isRetryable_coversQuotasAndServerErrors() {
        assertTrue(GoogleDocApiClient.isRetryable(429, null));
        assertTrue(GoogleDocApiClient.isRetryable(500, null));
        assertTrue(GoogleDocApiClient.isRetryable(503, "backendError"));
        assertTrue(GoogleDocApiClient.isRetryable(403, "rateLimitExceeded"));
        assertTrue(GoogleDocApiClient.isRetryable(403, "userRateLimitExceeded"));
    }

    @Test
    void isRetryable_failsFastOnPermissionAndRequestErrors() {
        assertFalse(GoogleDocApiClient.isRetryable(403, "insufficientFilePermissions"));
        assertFalse(GoogleDocApiClient.isRetryable(403, null));
        assertFalse(GoogleDocApiClient.isRetryable(404, "notFound"));
        assertFalse(GoogleDocApiClient.isRetryable(400, null));
        assertFalse(GoogleDocApiClient.isRetryable(401, null));
    }
}
