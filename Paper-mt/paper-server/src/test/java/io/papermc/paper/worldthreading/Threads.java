package io.papermc.paper.worldthreading;

import ca.spottedleaf.moonrise.common.util.TickThread;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CyclicBarrier;
import java.util.function.IntConsumer;

/** Runs a task on several tick threads which start at the same time, and rethrows what they throw. */
final class Threads {

    private Threads() {}

    static void run(final int count, final IntConsumer task) {
        final ConcurrentLinkedQueue<Throwable> failures = new ConcurrentLinkedQueue<>();
        final CyclicBarrier start = new CyclicBarrier(count);
        final List<Thread> threads = new ArrayList<>();
        for (int i = 0; i < count; ++i) {
            final int index = i;
            final Thread thread = new TickThread(() -> {
                try {
                    start.await();
                    task.accept(index);
                } catch (final Throwable throwable) {
                    failures.add(throwable);
                }
            }, "Test tick thread #" + i);
            threads.add(thread);
            thread.start();
        }
        for (final Thread thread : threads) {
            try {
                thread.join();
            } catch (final InterruptedException ex) {
                throw new RuntimeException(ex);
            }
        }
        if (!failures.isEmpty()) {
            throw new AssertionError(failures.size() + " threads failed", failures.peek());
        }
    }
}
