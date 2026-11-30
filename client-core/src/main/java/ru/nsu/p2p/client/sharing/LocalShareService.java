package ru.nsu.p2p.client.sharing;

import java.io.IOException;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;
import java.util.function.Function;
import ru.nsu.p2p.client.error.ClientOperationExceptions;
import ru.nsu.p2p.common.error.ClientOperationException;
import ru.nsu.p2p.common.error.ErrorCode;
import ru.nsu.p2p.common.error.OperationError;
import ru.nsu.p2p.common.transfer.ShareSnapshot;

final class LocalShareService {

    private final ShareSessionCatalog catalog;
    private final SharedDirectoryScanner scanner;
    private final Executor fileExecutor;

    LocalShareService(ShareSessionCatalog catalog, SharedDirectoryScanner scanner, Executor fileExecutor) {
        if (catalog == null || scanner == null || fileExecutor == null) {
            throw ClientOperationExceptions.createInvalidArgumentException(
                "Переданы невалидные аргументы в конструктор LocalShareService"
            );
        }

        this.catalog = catalog;
        this.fileExecutor = fileExecutor;
        this.scanner = scanner;
   }

    CompletionStage<ShareSnapshot> stopShare(String shareId) {
        return withShareSession(shareId, ShareSession::stop);
    }

    CompletionStage<ShareSnapshot> resumeShare(String shareId) {
        return withShareSession(shareId, ShareSession::resume);
    }

    CompletionStage<List<ShareSnapshot>> listShares() {
        return CompletableFuture.completedFuture(catalog.listShares());
    }

    Set<String> getActiveFileIds() {
        return catalog.getActiveFileIds();
    }

    CompletionStage<List<ShareSnapshot>> refreshShares() {
        return CompletableFuture.supplyAsync(() -> {
            try {
                scanner.refresh();
                return catalog.listShares();
            } catch (IOException e) {
                throw new CompletionException(e);
            }
        }, fileExecutor);
    }

    private CompletionStage<ShareSnapshot> withShareSession(
        String shareId,
        Function<ShareSession, ShareSnapshot> function
    ) {
        try {
            ShareSession session = catalog.findByShareId(shareId).orElseThrow(() ->
                new ClientOperationException(
                    new OperationError(
                        ErrorCode.NOT_FOUND,
                        "Сессия с таким shareId не найдена",
                        false
                    )
                )
            );

            return CompletableFuture.completedFuture(function.apply(session));

        } catch (ClientOperationException e) {
            return CompletableFuture.failedFuture(e);
        }
    }
}
