package ru.nsu.p2p.client.sharing;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;
import java.util.function.Function;
import java.util.function.Supplier;
import ru.nsu.p2p.client.error.ClientOperationExceptions;
import ru.nsu.p2p.client.file.hashes.Sha256FileHashProvider;
import ru.nsu.p2p.client.file.manifest.ManifestBuilder;
import ru.nsu.p2p.common.error.ClientOperationException;
import ru.nsu.p2p.common.error.ErrorCode;
import ru.nsu.p2p.common.error.OperationError;
import ru.nsu.p2p.common.transfer.PublishRequest;
import ru.nsu.p2p.common.transfer.ShareSnapshot;
import ru.nsu.p2p.common.transfer.ShareState;

public final class LocalShareService implements ShareService{

    private final ShareSessionCatalog catalog;
    private final SharedDirectoryScanner scanner;
    private final Executor fileExecutor;
    private final SharedFileProvider fileProvider;
    private final ManifestPublisher manifestPublisher;
    private final LocalShareRegistrar registrar;
    private final Set<String> publishedShareIds = new HashSet<>();
    private CompletionStage<Void> publicationTail =
        CompletableFuture.completedFuture(null);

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
        return enqueuePublication(() ->
            sendManifest(session, request.title(), request.description())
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
        return withShareSession(shareId, ShareSession::resume)
                .thenCompose(snapshot -> {
                    ShareSession session = catalog.findByShareId(shareId)
                            .orElseThrow();

                    return publishIfNeeded(session)
                            .thenApply(ignored -> session.snapshot());
                });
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
        return CompletableFuture
            .supplyAsync(this::scanSessions, fileExecutor)
            .thenCompose(this::publishDiscoveredShares)
            .thenApply(ignored -> catalog.listShares());
    }

    private List<ShareSession> scanSessions() {
        try {
            scanner.refresh();
            return catalog.listSessions();
        } catch (IOException e) {
            throw new CompletionException(e);
        }
    }

    private CompletionStage<Void> publishDiscoveredShares(List<ShareSession> sessions) {
        var publications = sessions.stream()
            .map(this::publishIfNeeded)
            .map(CompletionStage::toCompletableFuture)
            .toArray(CompletableFuture<?>[]::new);

        return CompletableFuture.allOf(publications);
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

    private synchronized CompletionStage<Void> enqueuePublication(
        Supplier<CompletionStage<Void>> publication
    ) {
        CompletionStage<Void> next = publicationTail
            .thenComposeAsync(ignored -> publication.get(), fileExecutor);

        // Ошибку получает вызывающий код. Следующая операция сможет начаться.
        publicationTail = next.handle((ignored, failure) -> null);
        return next;
    }

    private CompletionStage<Void> sendManifest(
        ShareSession session,
        String title,
        String description
    ) {
        return manifestPublisher.publish(session.getFile().manifest(), title, description)
            .thenRun(() -> publishedShareIds.add(session.getShareId()));
    }

    /**
     * Повторно публикует активные раздачи
     * после восстановления подключения к трекеру.
     */
    public CompletionStage<Void> republishActiveShares() {
        return enqueuePublication(() -> {
            publishedShareIds.clear();
            return CompletableFuture.completedFuture(null);
        }).thenCompose(ignored ->
                publishDiscoveredShares(catalog.listSessions())
        );
    }

    private CompletionStage<Void> publishIfNeeded(ShareSession session) {
        return enqueuePublication(() -> {
            if (publishedShareIds.contains(session.getShareId())
                || session.getState() != ShareState.SHARING) {
                return CompletableFuture.completedFuture(null);
            }

            SharedFile file = session.getFile();
            return sendManifest(session, file.title(), file.description());
        });
    }
}
