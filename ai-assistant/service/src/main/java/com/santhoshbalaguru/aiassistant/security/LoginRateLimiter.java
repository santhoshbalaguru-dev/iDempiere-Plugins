package com.santhoshbalaguru.aiassistant.security;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import org.springframework.stereotype.Component;

/** Blocks a key (client address or user name) after too many failed logins in a time window. */
@Component
public class LoginRateLimiter {

    private static final int MAX_FAILURES = 5;
    private static final Duration WINDOW = Duration.ofMinutes(15);
    private static final int MAX_KEYS = 10_000;

    private final Map<String, Deque<Instant>> failures = new HashMap<>();

    public synchronized boolean isBlocked(String key) {
        Deque<Instant> q = failures.get(key);
        if (q == null) {
            return false;
        }
        Instant cutoff = Instant.now().minus(WINDOW);
        while (!q.isEmpty() && q.peekFirst().isBefore(cutoff)) {
            q.pollFirst();
        }
        if (q.isEmpty()) {
            failures.remove(key);
            return false;
        }
        return q.size() >= MAX_FAILURES;
    }

    public synchronized void recordFailure(String key) {
        if (failures.size() >= MAX_KEYS) {
            failures.clear(); // crude memory bound
        }
        failures.computeIfAbsent(key, k -> new ArrayDeque<>()).addLast(Instant.now());
    }

    public synchronized void reset(String key) {
        failures.remove(key);
    }
}