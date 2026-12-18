package ru.nsu.p2p.client.download;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class DownloadAttemptTest {

    @Test
    void finishedCompletesOnlyAfterActionReturns() throws Exception {
        var entered = new CountDownLatch(1);
        var allowReturn = new CountDownLatch(1);

        var attempt = new DownloadAttempt(() -> {
            entered.countDown();
            try {
                allowReturn.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError("Тестовая задача неожиданно прервана", e);
            }
        });

        var finished = attempt.finished().toCompletableFuture();

        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            workers.execute(attempt);

            try {
                assertTrue(entered.await(2, TimeUnit.SECONDS));
                assertFalse(finished.isDone());
            } finally {
                allowReturn.countDown();
            }

            finished.get(2, TimeUnit.SECONDS);
        }
    }
}