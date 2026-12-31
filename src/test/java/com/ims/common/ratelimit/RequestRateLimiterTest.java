package com.ims.common.ratelimit;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

class RequestRateLimiterTest {

    private final RequestRateLimiter limiter = new RequestRateLimiter();

    @Test
    void enforcesEachLimitPerKey() {
        var two = new RequestRateLimiter.Limit(2, Duration.ofMinutes(1));
        var three = new RequestRateLimiter.Limit(3, Duration.ofHours(1));
        assertThat(limiter.tryAcquire("a", two, three)).isTrue();
        assertThat(limiter.tryAcquire("a", two, three)).isTrue();
        assertThat(limiter.tryAcquire("a", two, three)).isFalse();
        assertThat(limiter.tryAcquire("a", three)).isTrue();
        assertThat(limiter.tryAcquire("a", three)).isFalse();
        assertThat(limiter.tryAcquire("b", two, three)).isTrue();
    }

    @Test
    void allowsRequestsAgainAfterTheWindow() throws InterruptedException {
        var limit = new RequestRateLimiter.Limit(1, Duration.ofMillis(50));
        assertThat(limiter.tryAcquire("a", limit)).isTrue();
        assertThat(limiter.tryAcquire("a", limit)).isFalse();
        Thread.sleep(80);
        assertThat(limiter.tryAcquire("a", limit)).isTrue();
    }
}
