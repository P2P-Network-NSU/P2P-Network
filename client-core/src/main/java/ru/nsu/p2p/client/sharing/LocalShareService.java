package ru.nsu.p2p.client.sharing;

import static java.util.concurrent.Executors.newSingleThreadExecutor;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;
import java.util.function.Function;
import ru.nsu.p2p.client.error.ClientOperationExceptions;
import ru.nsu.p2p.client.file.hashes.Sha256FileHashProvider;
import ru.nsu.p2p.client.file.manifest.ManifestBuilder;
import ru.nsu.p2p.common.error.ClientOperationException;
import ru.nsu.p2p.common.error.ErrorCode;
import ru.nsu.p2p.common.error.OperationError;
import ru.nsu.p2p.common.transfer.ShareSnapshot;

public final class LocalShareService {

    private final ShareSessionCatalog catalog;
    private final SharedDirectoryScanner scanner;
    private final Executor fileExecutor;
    private final SharedFileProvider fileProvider;

    LocalShareService(ShareSessionCatalog catalog, SharedDirectoryScanner scanner, Executor fileExecutor) {
        if (catalog == null || scanner == null || fileExecutor == null) {
            throw ClientOperationExceptions.createInvalidArgumentException(
                "Переданы невалидные аргументы в конструктор LocalShareService"
            );
        }

        this.catalog = catalog;
        this.fileExecutor = fileExecutor;
        this.scanner = scanner;
        this.fileProvider = new CatalogSharedFileProvider(catalog, new SharedFileReader());
   }

   public static LocalShareService create(Path sharedDirectory, Executor fileExecutor) {
       ShareSessionCatalog catalog = new ShareSessionCatalog();
       LocalShareRegistrar registrar = new LocalShareRegistrar(
           new ManifestBuilder(new Sha256FileHashProvider()),
           catalog
       );
       SharedDirectoryScanner scanner = new SharedDirectoryScanner(
           sharedDirectory,
           registrar
       );

       return new LocalShareService(catalog, scanner, fileExecutor);
   }

    public CompletionStage<ShareSnapshot> stopShare(String shareId) {
        return withShareSession(shareId, ShareSession::stop);
    }

    public CompletionStage<ShareSnapshot> resumeShare(String shareId) {
        return withShareSession(shareId, ShareSession::resume);
    }

    public CompletionStage<List<ShareSnapshot>> listShares() {
        return CompletableFuture.completedFuture(catalog.listShares());
    }

    public Set<String> getActiveFileIds() {
        return catalog.getActiveFileIds();
    }

    public CompletionStage<List<ShareSnapshot>> refreshShares() {
        return CompletableFuture.supplyAsync(() -> {
            try {
                scanner.refresh();
                return catalog.listShares();
            } catch (IOException e) {
                throw new CompletionException(e);
            }
        }, fileExecutor);
    }

    public SharedFileProvider fileProvider() {
        return fileProvider;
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
