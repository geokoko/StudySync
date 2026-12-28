package com.studysync.presentation.ui;

import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Component;

import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Shared daemon executor for off-FX-thread panel queries and file exports.
 * Tests can supply {@link #direct()} or a manual queue {@link Executor} for deterministic verification.
 */
@Component
public class UiExecutor implements Executor {

    private static final ExecutorService SHARED_FALLBACK = createPool("studysync-ui-shared-");

    private final ExecutorService pool;

    public UiExecutor() {
        this.pool = createPool("studysync-ui-worker-");
    }

    @Override
    public void execute(Runnable command) {
        if (!pool.isShutdown()) {
            pool.execute(command);
        }
    }

    @PreDestroy
    public void shutdown() {
        pool.shutdown();
        try {
            if (!pool.awaitTermination(3, TimeUnit.SECONDS)) {
                pool.shutdownNow();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            pool.shutdownNow();
        }
    }

    /** Runs tasks synchronously on the calling thread; intended for deterministic unit tests. */
    public static Executor direct() {
        return Runnable::run;
    }

    /** Fallback daemon executor for callers that construct panels outside Spring. */
    public static Executor shared() {
        return SHARED_FALLBACK;
    }

    private static ExecutorService createPool(String namePrefix) {
        AtomicInteger ids = new AtomicInteger(1);
        return Executors.newFixedThreadPool(2, runnable -> {
            Thread thread = new Thread(runnable, namePrefix + ids.getAndIncrement());
            thread.setDaemon(true);
            return thread;
        });
    }
}
