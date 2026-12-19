package ru.nsu.p2p.client.download;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;
import java.util.function.Supplier;
import ru.nsu.p2p.common.error.ClientOperationException;
import ru.nsu.p2p.common.error.ErrorCode;
import ru.nsu.p2p.common.error.OperationError;


/**
 * Представляет одну попытку скачивания в рамках существующей
 * сессии загрузки.
 *
 * <p>Управляет выполнением фоновой задачи, ожиданием сетевых
 * операций и обработкой запроса на остановку.
 *
 * <p>Остановка попытки прекращает ожидание сетевого результата,
 * не требуя немедленного завершения транспортной операции.
 *
 * <p>Каждый экземпляр предназначен для однократного выполнения.
 */
final class DownloadAttempt implements Runnable {

    private final CompletableFuture<Void> finished = new CompletableFuture<>();
    private boolean stopRequested;
    private CompletableFuture<?> pendingWait;
    private final Consumer<DownloadAttempt> action;
    private boolean started;

    DownloadAttempt(Consumer<DownloadAttempt> action) {
        this.action = action;
    }

    @Override
    public void run() {
        synchronized (this) {
            if (started || stopRequested) {
                return;
            }

            started = true;
        }

        try {
            action.accept(this);
            finished.complete(null);
        } catch (RuntimeException | Error failure) {
            finished.completeExceptionally(failure);
            throw failure;
        }
    }

    CompletionStage<Void> finished() {
        return finished.minimalCompletionStage();
    }

    void requestStop() {
        CompletableFuture<?> waitToStop;
        boolean stoppedBeforeStart;

        synchronized (this) {
            stopRequested = true;
            waitToStop = pendingWait;
            stoppedBeforeStart = !started;
        }

        if (stoppedBeforeStart) {
            finished.complete(null);
        }

        if (waitToStop != null) {
            waitToStop.completeExceptionally(stopped());
        }
    }

    synchronized boolean isStopRequested() {
        return stopRequested;
    }

    <T> T awaitNetwork(
        Supplier<CompletionStage<T>> startRequest,
        String interruptedMessage
    ) {
        CompletableFuture<T> response;
        CompletableFuture<T> wait;

        synchronized (this) {
            if (stopRequested) {
                throw stopped();
            }

            response = startRequest.get().toCompletableFuture();
            wait = response.copy();
            pendingWait = wait;
        }

        try {
            return DownloadAwait.await(wait, interruptedMessage);
        } catch (ClientOperationException e) {
            if (e.getCause() instanceof InterruptedException) {
                response.cancel(true);
            }
            throw e;
        } finally {
            synchronized (this) {
                pendingWait = null;
            }
        }
    }

    private static ClientOperationException stopped() {
        return new ClientOperationException(
            new OperationError(ErrorCode.CANCELED, "Попытка загрузки остановлена", false)
        );
    }
}