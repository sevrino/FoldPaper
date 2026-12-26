package io.papermc.paper.worldthreading;

import com.mojang.logging.LogUtils;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

/**
 * Stops splitting one kind of work of a world while its regions mostly wait for each other, for example
 * because a plugin listens to an event which every block update calls. Handing over between threads
 * for each event then costs more than what is gained. The result of the work is the same either way.
 *
 * <p>Only used by the thread ticking the world.
 */
public final class SplitLimiter {

    private static final Logger LOGGER = LogUtils.getLogger();
    /** Percentage of the time of all threads which may be spent waiting. */
    private static final double MAX_WAIT = Integer.getInteger("paper.region-threading.max-wait", 50) / 100.0;
    /** While plugin code stopped the other regions, which costs far more than waiting for a turn. */
    private static final double MAX_WAIT_ISOLATED = Math.min(MAX_WAIT, 0.35);
    private static final long MIN_NANOS = 5_000_000L;
    private static final double KEEP = 0.9;
    /** A thread which gets a core late can make a single time look bad, which is no reason for a long pause. */
    static final int MIN_BAD = 4;
    static final int MIN_PAUSE = 100;
    static final int MAX_PAUSE = 1600;

    private final String name;
    private double waited;
    private double total;
    private int pause;
    private int nextPause = MIN_PAUSE;
    private int bad; // in a row
    private int recorded;

    public SplitLimiter(final String name) {
        this.name = name;
    }

    /** Asked once each time there is enough work to be split. */
    boolean allow() {
        if (this.pause > 0) {
            --this.pause;
            return false;
        }
        return true;
    }

    void record(final long waited, final long total) {
        this.record(waited, total, false);
    }

    /**
     * @param waited part of {@code total}, the time all threads spent in their regions
     * @param isolated whether plugin code ran which had to stop the other regions
     */
    void record(final long waited, final long total, final boolean isolated) {
        final double limit = isolated ? MAX_WAIT_ISOLATED : MAX_WAIT;
        // recent ones count more, and long ones more than short ones
        this.bad = waited > total * limit ? this.bad + 1 : 0;
        this.waited = this.waited * KEEP + waited;
        this.total = this.total * KEEP + total;
        if (WorldTickCoordinator.DEBUG && ++this.recorded % 100 == 0) {
            LOGGER.info("Regions waited {}% of the time while ticking {}", Math.round(100.0 * this.waited / this.total), this.name);
        }
        if (this.total < MIN_NANOS) {
            return;
        }
        if (this.waited <= this.total * limit) {
            this.nextPause = MIN_PAUSE;
            return;
        }
        if (this.bad < MIN_BAD && !isolated) {
            return;
        }
        if (WorldTickCoordinator.DEBUG) {
            LOGGER.info("Not splitting {} for the next {} times, regions waited {}% of the time", this.name, this.nextPause, Math.round(100.0 * this.waited / this.total));
        }
        this.pause = this.nextPause;
        this.nextPause = Math.min(this.nextPause * 2, MAX_PAUSE);
        this.waited = this.total = 0.0;
        this.bad = 0;
    }

    static boolean allow(final @Nullable SplitLimiter limiter) {
        return limiter == null || limiter.allow();
    }
}
