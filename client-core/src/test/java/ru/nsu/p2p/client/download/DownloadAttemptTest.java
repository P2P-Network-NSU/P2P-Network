package ru.nsu.p2p.client.download;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import ru.nsu.p2p.common.error.ClientOperationException;
import ru.nsu.p2p.common.error.ErrorCode;

class DownloadAttemptTest {

    @Test
    void finishedCompletesOnlyAfterActionReturns() throws Exception {
        var entered = new CountDownLatch(1);
        var allowReturn = new CountDownLatch(1);

        var attempt = new DownloadAttempt(ignored -> {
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

    @Test
    void stopReleasesNetworkWaitAndLateReplyCannotRestartIt() throws Exception {
        var reply = new CompletableFuture<byte[]>();
        var entered = new CountDownLatch(1);
        var attempt = new DownloadAttempt(ignored -> {});

        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var result = workers.submit(() -> {
                entered.countDown();
                return attempt.awaitNetwork(() -> reply, "Ожидание чанка прервано");
            });

            try {
                assertTrue(entered.await(2, TimeUnit.SECONDS));

                attempt.requestStop();

                var failure = assertThrows(
                    ExecutionException.class,
                    () -> result.get(2, TimeUnit.SECONDS)
                );
                var stopped = assertInstanceOf(
                    ClientOperationException.class, failure.getCause()
                );
                assertEquals(ErrorCode.CANCELED, stopped.getError().code());

                // Транспорт прислал ответ уже после выхода рабочего потока.
                assertTrue(reply.complete(new byte[] {1, 2, 3}));
            } finally {
                reply.cancel(true);
            }
        }
    }

    @Test
    void stoppedAttemptDoesNotStartANetworkRequest() {
        var attempt = new DownloadAttempt(ignored -> {});
        var requestCount = new AtomicInteger();

        attempt.requestStop();

        var failure = assertThrows(ClientOperationException.class, () ->
            attempt.awaitNetwork(() -> {
                requestCount.incrementAndGet();
                return CompletableFuture.completedFuture(new byte[] {1, 2, 3});
            }, "Ожидание чанка прервано")
        );

        assertEquals(ErrorCode.CANCELED, failure.getError().code());
        assertEquals(0, requestCount.get());
    }

    @Test
    void stoppingQueuedAttemptPreventsExecution() {
        var executions = new AtomicInteger();

        var attempt = new DownloadAttempt(
            ignored -> executions.incrementAndGet()
        );

        attempt.requestStop();

        assertTrue(attempt.isStopRequested());
        assertTrue(attempt.finished().toCompletableFuture().isDone());

        // Исполнитель позднее добрался до задачи.
        attempt.run();

        assertEquals(0, executions.get());
        assertTrue(attempt.finished().toCompletableFuture().isDone());
    }
}