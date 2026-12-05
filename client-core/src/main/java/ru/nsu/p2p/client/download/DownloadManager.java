package ru.nsu.p2p.client.download;

import java.io.IOException;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.Executor;
import ru.nsu.p2p.client.error.ClientOperationExceptions;
import ru.nsu.p2p.client.file.ChunkAssembler;
import ru.nsu.p2p.client.file.ChunkAssemblerFactory;
import ru.nsu.p2p.client.tracker.TrackerGateway;
import ru.nsu.p2p.common.error.ClientOperationException;
import ru.nsu.p2p.common.error.ErrorCode;
import ru.nsu.p2p.common.error.OperationError;
import ru.nsu.p2p.common.model.FileManifest;
import ru.nsu.p2p.common.transfer.DownloadRequest;
import ru.nsu.p2p.common.transfer.TransferSnapshot;

public final class DownloadManager implements DownloadService {

    private final TrackerGateway tracker;
    private final ChunkAssemblerFactory assemblerFactory;
    private final Executor fileExecutor;

    public DownloadManager(
        TrackerGateway tracker,
        ChunkAssemblerFactory assemblerFactory,
        Executor fileExecutor
    ) {
        if (tracker == null || assemblerFactory == null || fileExecutor == null) {
            throw ClientOperationExceptions.createInvalidArgumentException(
                "Не заданы зависимости менеджера загрузок"
            );
        }

        this.tracker = tracker;
        this.assemblerFactory = assemblerFactory;
        this.fileExecutor = fileExecutor;
    }

    private final ConcurrentMap<String, DownloadSession> sessions =
        new ConcurrentHashMap<>();

    @Override
    public CompletionStage<TransferSnapshot> start(DownloadRequest request) {
        if (request == null || request.fileId() == null || request.fileId().isBlank()) {
            return CompletableFuture.failedFuture(
                ClientOperationExceptions.createInvalidArgumentException(
                    "Не указан идентификатор скачиваемого файла"
                )
            );
        }
        if (request.targetPath() == null || request.targetPath().isBlank()) {
            return CompletableFuture.failedFuture(
                ClientOperationExceptions.createInvalidArgumentException(
                    "Не указан каталог сохранения"
                )
            );
        }

        Path destination;
        try {
            destination = Path.of(request.targetPath());
        } catch (InvalidPathException e) {
            return CompletableFuture.failedFuture(
                ClientOperationExceptions.createInvalidArgumentException(
                    "Некорректный путь к каталогу сохранения"
                )
            );
        }

        return tracker.getManifest(request.fileId())
            .thenApplyAsync(manifest -> {
                DownloadSession session = prepareSession(
                    request.fileId(), manifest, destination
                );
                register(session);
                return session.snapshot();
            }, fileExecutor);
    }

    private DownloadSession prepareSession(
        String requestedFileId,
        FileManifest manifest,
        Path destination
    ) {
        if (manifest == null || !requestedFileId.equals(manifest.fileId())) {
            throw new ClientOperationException(new OperationError(
                ErrorCode.INCOMPATIBLE_MANIFEST,
                "Манифест не соответствует запрошенному файлу",
                false
            ));
        }

        String transferId = UUID.randomUUID().toString();
        try {
            ChunkAssembler assembler = assemblerFactory.create(manifest, destination);
            return new DownloadSession(transferId, manifest, assembler);
        } catch (IOException e) {
            throw new ClientOperationException(new OperationError(
                ErrorCode.IO_ERROR,
                "Не удалось создать сборщик для файла " + requestedFileId,
                false
            ), e);
        }
    }

    @Override
    public CompletionStage<TransferSnapshot> pause(String transferId) {
        return CompletableFuture.failedFuture(
            new UnsupportedOperationException("pause ещё не реализован")
        );
    }

    @Override
    public CompletionStage<TransferSnapshot> resume(String transferId) {
        return CompletableFuture.failedFuture(
            new UnsupportedOperationException("resume ещё не реализован")
        );
    }

    @Override
    public CompletionStage<TransferSnapshot> cancel(String transferId) {
        return CompletableFuture.failedFuture(
            new UnsupportedOperationException("cancel ещё не реализован")
        );
    }


    @Override
    public CompletionStage<TransferSnapshot> get(String transferId) {
        if (transferId == null || transferId.isBlank()) {
            return CompletableFuture.failedFuture(
                ClientOperationExceptions.createInvalidArgumentException(
                    "Не указан идентификатор загрузки"
                )
            );
        }

        var session = sessions.get(transferId);
        if (session == null) {
            var error = new OperationError(
                ErrorCode.NOT_FOUND,
                "Загрузка не найдена: " + transferId,
                false
            );
            return CompletableFuture.failedFuture(new ClientOperationException(error));
        }

        return CompletableFuture.completedFuture(session.snapshot());
    }


    @Override
    public CompletionStage<List<TransferSnapshot>> list() {
        var snapshots = sessions.values().stream()
            .map(DownloadSession::snapshot)
            .toList();

        return CompletableFuture.completedFuture(snapshots);
    }

    @Override
    public CompletionStage<String> saveCopy(String transferId, Path targetPath) {
        return CompletableFuture.failedFuture(
            new UnsupportedOperationException("saveCopy ещё не реализован")
        );
    }

    @Override
    public void prioritizeOffset(String transferId, long byteOffset) {
        throw new UnsupportedOperationException("prioritizeOffset ещё не реализован");
    }

    void register(DownloadSession session) {
        var previous = sessions.putIfAbsent(session.transferId(), session);
        if (previous != null) {
            throw ClientOperationExceptions.createInvalidStateException(
                "Загрузка уже зарегистрирована: " + session.transferId()
            );
        }
    }
}
