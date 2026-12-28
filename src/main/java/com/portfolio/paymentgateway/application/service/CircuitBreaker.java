package com.portfolio.paymentgateway.application.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.function.Supplier;

public final class CircuitBreaker {

    private final int failureThreshold;
    private final Duration openDuration;
    private final Clock clock;
    private int consecutiveFailures;
    private State state = State.CLOSED;
    private Instant openedAt;
    private long generation;

    public CircuitBreaker(int failureThreshold, Duration openDuration, Clock clock) {
        if (failureThreshold < 1) {
            throw new IllegalArgumentException("Failure threshold must be positive");
        }
        if (openDuration == null || openDuration.isNegative() || openDuration.isZero()) {
            throw new IllegalArgumentException("Open duration must be positive");
        }
        this.failureThreshold = failureThreshold;
        this.openDuration = openDuration;
        this.clock = Objects.requireNonNull(clock, "Clock is required");
    }

    public <T> T execute(Supplier<T> operation) {
        Objects.requireNonNull(operation);
        long ticket = acquirePermission();
        boolean success = false;
        try {
            T result = operation.get();
            success = true;
            return result;
        } finally {
            complete(ticket, success);
        }
    }

    // Only the state transition is synchronized. Bank calls run outside the monitor.
    private synchronized long acquirePermission() {
        if (state == State.HALF_OPEN) {
            throw new CircuitOpenException();
        }
        if (state == State.OPEN) {
            if (clock.instant().isBefore(openedAt.plus(openDuration))) {
                throw new CircuitOpenException();
            }
            state = State.HALF_OPEN;
        }
        return generation;
    }

    private synchronized void complete(long ticket, boolean success) {
        // A slow call from before the outage must not affect the recovered circuit.
        if (ticket != generation) return;
        if (success) {
            consecutiveFailures = 0;
            state = State.CLOSED;
        } else if (state == State.HALF_OPEN || ++consecutiveFailures >= failureThreshold) {
            openedAt = clock.instant();
            state = State.OPEN;
            generation++;
        }
    }

    synchronized State state() {
        return state;
    }

    enum State {
        CLOSED,
        OPEN,
        HALF_OPEN
    }

    public static final class CircuitOpenException extends RuntimeException {

        public CircuitOpenException() {
            super("Bank simulator circuit is open");
        }
    }
}
