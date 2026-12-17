package com.ledge;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** Test helper: run n tasks that really race. */
public final class Concurrency {

    private Concurrency() {
    }

    public interface Task {
        void run(int i) throws Exception;
    }

    /**
     * Starts {@code n} virtual threads, holds them at a start gate, releases them all at once,
     * and waits for every one. Any exception a task doesn't catch fails the test.
     */
    public static void runConcurrently(int n, Task task) throws Exception {
        CountDownLatch startGate = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                int index = i;
                futures.add(pool.submit(() -> {
                    startGate.await();
                    task.run(index);
                    return null;
                }));
            }
            startGate.countDown();
            for (Future<?> f : futures) {
                f.get();
            }
        }
    }
}
