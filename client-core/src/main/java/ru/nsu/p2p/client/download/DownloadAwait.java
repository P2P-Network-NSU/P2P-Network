package ru.nsu.p2p.client.download;

import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import ru.nsu.p2p.common.error.ClientOperationException;
import ru.nsu.p2p.common.error.ErrorCode;
import ru.nsu.p2p.common.error.OperationError;

final class DownloadAwait {

    private DownloadAwait() {}

    static <T> T await(CompletionStage<T> operation, String interruptedMessage) {
        var response = operation.toCompletableFuture();

        try {
            return response.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            response.cancel(true);

            throw new ClientOperationException(
                new OperationError(ErrorCode.CANCELED, interruptedMessage, false),
                e
            );
        } catch (ExecutionException e) {
            if (e.getCause() instanceof ClientOperationException failure) {
                throw failure;
            }
            throw new CompletionException(e.getCause());
        }
    }
}