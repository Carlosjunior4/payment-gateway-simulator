package com.portfolio.paymentgateway.application.service;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class CircuitBreakerTest {

    private static final Instant START = Instant.parse("2026-01-01T10:00:00Z");

    @Test
    void opensAfterConfiguredFailuresAndRejectsCallsUntilResetTimeout() {
        MutableClock clock = new MutableClock(START);
        CircuitBreaker breaker = new CircuitBreaker(2, Duration.ofSeconds(10), clock);

        assertThrows(IllegalStateException.class, () -> breaker.execute(() -> {
            throw new IllegalStateException("unavailable");
        }));
        assertThrows(IllegalStateException.class, () -> breaker.execute(() -> {
            throw new IllegalStateException("unavailable");
        }));
        assertEquals(CircuitBreaker.State.OPEN, breaker.state());
        assertThrows(CircuitBreaker.CircuitOpenException.class, () -> breaker.execute(() -> "not called"));

        clock.set(START.plusSeconds(11));
        assertEquals("recovered", breaker.execute(() -> "recovered"));
        assertEquals(CircuitBreaker.State.CLOSED, breaker.state());
    }

    @Test
    void rejectsInvalidThresholdAndTimeout() {
        Clock clock = Clock.systemUTC();

        assertThrows(IllegalArgumentException.class,
                () -> new CircuitBreaker(0, Duration.ofSeconds(1), clock));
        assertThrows(IllegalArgumentException.class,
                () -> new CircuitBreaker(1, Duration.ZERO, clock));
    }

    @Test
    void onlyOneProbeCanRunAndFailedProbeRestartsTimeout() {
        var clock = new MutableClock(START);
        var breaker = new CircuitBreaker(1, Duration.ofSeconds(10), clock);
        assertThrows(IllegalStateException.class, () -> breaker.execute(() -> {
            throw new IllegalStateException();
        }));
        clock.set(START.plusSeconds(10));
        assertThrows(IllegalStateException.class, () -> breaker.execute(() -> {
            assertEquals(CircuitBreaker.State.HALF_OPEN, breaker.state());
            assertThrows(CircuitBreaker.CircuitOpenException.class, () -> breaker.execute(() -> "second probe"));
            throw new IllegalStateException();
        }));
        clock.set(START.plusSeconds(19));
        assertThrows(CircuitBreaker.CircuitOpenException.class, () -> breaker.execute(() -> "early"));
        clock.set(START.plusSeconds(20));
        assertEquals("ok", breaker.execute(() -> "ok"));
    }

    @Test
    void delayedFailureCannotReopenRecoveredCircuit() throws Exception {
        var clock = new MutableClock(START);
        var breaker = new CircuitBreaker(1, Duration.ofSeconds(10), clock);
        var started = new java.util.concurrent.CompletableFuture<Void>();
        var finish = new java.util.concurrent.CompletableFuture<Void>();
        var late = java.util.concurrent.CompletableFuture.runAsync(() ->
                assertThrows(IllegalStateException.class, () -> breaker.execute(() -> {
                    started.complete(null);
                    finish.orTimeout(5, java.util.concurrent.TimeUnit.SECONDS).join();
                    throw new IllegalStateException("late");
                })));
        try {
            started.get(5, java.util.concurrent.TimeUnit.SECONDS);
            assertThrows(IllegalStateException.class, () -> breaker.execute(() -> {
                throw new IllegalStateException("offline");
            }));
            clock.set(START.plusSeconds(10));
            breaker.execute(() -> "ok");
        } finally {
            finish.complete(null);
        }
        late.get(5, java.util.concurrent.TimeUnit.SECONDS);
        assertEquals(CircuitBreaker.State.CLOSED, breaker.state());
    }

    private static final class MutableClock extends Clock {
        private final AtomicReference<Instant> now;

        private MutableClock(Instant initial) {
            this.now = new AtomicReference<>(initial);
        }

        private void set(Instant instant) {
            now.set(instant);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now.get();
        }
    }
}
