package com.ims.common.ratelimit;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Sliding-window limiter held in memory. Counts are per backend instance and reset on restart, which suits
 * the current single-instance deployment.
 */
@Component
public class RequestRateLimiter {

    private static final Duration MAX_WINDOW = Duration.ofHours(1);

    private final Cache<String, Deque<Instant>> requests = Caffeine.newBuilder()
            .maximumSize(100_000)
            .expireAfterWrite(MAX_WINDOW)
            .build();

    public record Limit(int maxRequests, Duration window) {
        public Limit {
            if (maxRequests < 1 || window.compareTo(MAX_WINDOW) > 0) {
                throw new IllegalArgumentException("Limit must allow at least one request within at most one hour");
            }
        }
    }

    /** Records the request and returns true only if every limit allows it. Rejected requests are not counted. */
    public boolean tryAcquire(String key, Limit... limits) {
        Instant now = Instant.now();
        boolean[] allowed = {false};
        requests.asMap().compute(key, (k, existing) -> {
            Deque<Instant> times = existing != null ? existing : new ArrayDeque<>();
            while (!times.isEmpty() && !times.peekFirst().isAfter(now.minus(MAX_WINDOW))) {
                times.pollFirst();
            }
            for (Limit limit : limits) {
                Instant windowStart = now.minus(limit.window());
                if (times.stream().filter(t -> t.isAfter(windowStart)).count() >= limit.maxRequests()) {
                    return times;
                }
            }
            times.addLast(now);
            allowed[0] = true;
            return times;
        });
        return allowed[0];
    }
}
