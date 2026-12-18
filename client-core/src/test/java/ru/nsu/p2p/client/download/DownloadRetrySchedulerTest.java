package ru.nsu.p2p.client.download;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import ru.nsu.p2p.common.error.ClientOperationException;

class DownloadRetrySchedulerTest {

    @Test
    void periodicallyExecutesRetryOperation() throws InterruptedException {
        var executions = new CountDownLatch(3);

        try (var scheduler = new DownloadRetryScheduler(
            executions::countDown
        )) {
            scheduler.start(Duration.ofMillis(20));

            assertTrue(
                executions.await(3, TimeUnit.SECONDS),
                "Планировщик не выполнил три повторных запуска"
            );
        }
    }

    @Test
    void continuesAfterRetryOperationFails() throws InterruptedException {
        var attempts = new AtomicInteger();
        var successfulExecution = new CountDownLatch(1);

        try (var scheduler = new DownloadRetryScheduler(() -> {
            if (attempts.incrementAndGet() == 1) {
                throw new IllegalStateException("Test failure");
            }

            successfulExecution.countDown();
        })) {
            scheduler.start(Duration.ofMillis(20));

            assertTrue(
                successfulExecution.await(3, TimeUnit.SECONDS),
                "Планировщик остановился после исключения"
            );

            assertTrue(attempts.get() >= 2);
        }
    }

    @Test
    void rejectsSecondStart() {
        try (var scheduler = new DownloadRetryScheduler(() -> {})) {
            scheduler.start(Duration.ofSeconds(1));

            assertThrows(
                ClientOperationException.class,
                () -> scheduler.start(Duration.ofSeconds(1))
            );
        }
    }

    @Test
    void rejectsInvalidInterval() {
        try (var scheduler = new DownloadRetryScheduler(() -> {})) {
            assertThrows(
                ClientOperationException.class,
                () -> scheduler.start(Duration.ZERO)
            );

            assertThrows(
                ClientOperationException.class,
                () -> scheduler.start(Duration.ofSeconds(-1))
            );

            assertThrows(
                ClientOperationException.class,
                () -> scheduler.start(null)
            );
        }
    }

    @Test
    void rejectsStartAfterClose() {
        var scheduler = new DownloadRetryScheduler(() -> {});

        scheduler.close();
        scheduler.close();

        assertThrows(
            ClientOperationException.class,
            () -> scheduler.start(Duration.ofSeconds(1))
        );
    }
}