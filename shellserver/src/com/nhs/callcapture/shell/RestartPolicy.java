package com.nhs.callcapture.shell;

import android.os.SystemClock;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * JemRec-style restart backoff policy:
 * Up to 3 fast restarts within 60s (250 ms, 500 ms, 750 ms),
 * then slows down to 10 s retries so transient audioserver crashes recover
 * without spinning CPU.
 */
final class RestartPolicy {

    private static final long WINDOW_MS = 60_000L;
    private static final int FAST_LIMIT = 3;
    private static final long[] FAST_DELAYS_MS = {250L, 500L, 750L};
    private static final long SLOW_DELAY_MS = 10_000L;

    private final Deque<Long> recentStarts = new ArrayDeque<>();

    long nextDelayMs() {
        long now = SystemClock.elapsedRealtime();
        while (!recentStarts.isEmpty() && now - recentStarts.peekFirst() > WINDOW_MS) {
            recentStarts.removeFirst();
        }
        int count = recentStarts.size();
        recentStarts.addLast(now);
        if (count < FAST_LIMIT) {
            return FAST_DELAYS_MS[count];
        }
        return SLOW_DELAY_MS;
    }

    static boolean sleepInterruptibly(long ms, AtomicBoolean running) {
        long deadline = SystemClock.elapsedRealtime() + ms;
        while (running.get()) {
            long rem = deadline - SystemClock.elapsedRealtime();
            if (rem <= 0) {
                return true;
            }
            SystemClock.sleep(Math.min(250L, rem));
        }
        return false;
    }
}
