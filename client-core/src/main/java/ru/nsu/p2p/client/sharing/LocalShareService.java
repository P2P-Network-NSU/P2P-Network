package ru.nsu.p2p.client.sharing;

import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Function;
import ru.nsu.p2p.client.error.ClientOperationExceptions;
import ru.nsu.p2p.common.error.ClientOperationException;
import ru.nsu.p2p.common.error.ErrorCode;
import ru.nsu.p2p.common.error.OperationError;
import ru.nsu.p2p.common.transfer.ShareSnapshot;

final class LocalShareService {

    private final ShareSessionCatalog catalog;
    LocalShareService(ShareSessionCatalog catalog) {
        if (catalog == null) {
            throw ClientOperationExceptions.createInvalidArgumentException(
                "Передан невалидный catalog в конструктор LocalShareService"
            );
        }

       this.catalog = catalog;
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
