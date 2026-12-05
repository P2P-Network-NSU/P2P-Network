package ru.nsu.p2p.client.sharing;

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
import ru.nsu.p2p.common.transfer.PublishRequest;
import ru.nsu.p2p.common.transfer.ShareSnapshot;

public final class LocalShareService implements ShareService{

    private final ShareSessionCatalog catalog;
    private final SharedDirectoryScanner scanner;
    private final Executor fileExecutor;
    private final SharedFileProvider fileProvider;
    private final ManifestPublisher manifestPublisher;
    private final LocalShareRegistrar registrar;

    LocalShareService(
        ShareSessionCatalog catalog,
        SharedDirectoryScanner scanner,
        Executor fileExecutor,
        ManifestPublisher publisher,
        LocalShareRegistrar registrar
    ) {
        if (catalog == null
            || scanner == null
            || fileExecutor == null
            || publisher == null
            || registrar == null
        ) {
            throw ClientOperationExceptions.createInvalidArgumentException(
                "Переданы невалидные аргументы в конструктор LocalShareService"
            );
        }

        this.catalog = catalog;
        this.fileExecutor = fileExecutor;
        this.scanner = scanner;
        this.manifestPublisher = publisher;
        this.registrar = registrar;
        this.fileProvider = new CatalogSharedFileProvider(catalog, new SharedFileReader());
   }

   public static LocalShareService create(
       Path sharedDirectory,
       Executor fileExecutor,
       ManifestPublisher publisher
   ) {
       ShareSessionCatalog catalog = new ShareSessionCatalog();
       LocalShareRegistrar registrar = new LocalShareRegistrar(
           new ManifestBuilder(new Sha256FileHashProvider()),
           catalog
       );
       SharedDirectoryScanner scanner = new SharedDirectoryScanner(
           sharedDirectory,
           registrar
       );

       return new LocalShareService(catalog, scanner, fileExecutor, publisher, registrar);
   }

    @Override
    public CompletionStage<ShareSnapshot> publish(PublishRequest request) {
        if (request == null || request.localPath() == null) {
            return CompletableFuture.failedFuture(
                ClientOperationExceptions.createInvalidArgumentException(
                    "Не указан файл для публикации"
                )
            );
        }

        if (request.title() == null || request.title().isBlank()) {
            return CompletableFuture.failedFuture(
                ClientOperationExceptions.createInvalidArgumentException(
                    "Не указано название раздачи"
                )
            );
        }

        return CompletableFuture
            .supplyAsync(() -> prepareShare(request), fileExecutor)
            .thenCompose(session -> publishManifest(session, request));
    }

    private ShareSession prepareShare(PublishRequest request) {
        return registrar.getOrRegister(
            request.localPath(),
            request.title(),
            request.description(),
            "application/octet-stream"
        );
    }

    private CompletionStage<ShareSnapshot> publishManifest(
        ShareSession session,
        PublishRequest request
    ) {
        return manifestPublisher.publish(
            session.getFile().manifest(),
            request.title(),
            request.description()
        ).thenApply(ignored -> session.snapshot());
    }

    @Override
    public CompletionStage<ShareSnapshot> shareDownloaded(String transferId) {
        return CompletableFuture.failedFuture(
            new UnsupportedOperationException("shareDownloaded ещё не реализован")
        );
    }

    @Override
    public CompletionStage<ShareSnapshot> stopShare(String shareId) {
        return withShareSession(shareId, ShareSession::stop);
    }

    @Override
    public CompletionStage<ShareSnapshot> resumeShare(String shareId) {
        return withShareSession(shareId, ShareSession::resume);
    }

    @Override
    public CompletionStage<List<ShareSnapshot>> listShares() {
        return CompletableFuture.completedFuture(catalog.listShares());
    }

    @Override
    public Set<String> getActiveFileIds() {
        return catalog.getActiveFileIds();
    }

    @Override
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
