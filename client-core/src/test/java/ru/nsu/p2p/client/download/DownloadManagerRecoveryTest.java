package ru.nsu.p2p.client.download;

import static java.util.concurrent.CompletableFuture.completedFuture;
import static java.util.concurrent.CompletableFuture.failedFuture;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static ru.nsu.p2p.common.protocol.ProtocolRules.CHUNK_SIZE_BYTES;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import ru.nsu.p2p.client.file.assembler.FileAssemblerFactory;
import ru.nsu.p2p.client.file.hashes.Sha256FileHashProvider;
import ru.nsu.p2p.client.file.manifest.ManifestBuilder;
import ru.nsu.p2p.client.peer.PeerTransfer;
import ru.nsu.p2p.client.tracker.TrackerGateway;
import ru.nsu.p2p.common.error.ClientOperationException;
import ru.nsu.p2p.common.error.ErrorCode;
import ru.nsu.p2p.common.error.OperationError;
import ru.nsu.p2p.common.model.FileManifest;
import ru.nsu.p2p.common.model.PeerAddress;
import ru.nsu.p2p.common.model.PeerInfo;
import ru.nsu.p2p.common.model.PeerList;
import ru.nsu.p2p.common.transfer.DownloadRequest;
import ru.nsu.p2p.common.transfer.TransferSnapshot;
import ru.nsu.p2p.common.transfer.TransferState;

/**
 * Проверяет восстановление незавершённых загрузок
 * после перезапуска менеджера загрузок.
 */
class DownloadManagerRecoveryTest {

    @TempDir
    Path root;

    private final byte[] data = new byte[2 * CHUNK_SIZE_BYTES + 3];
    private final List<Integer> requested = new ArrayList<>();

    private Path source;
    private Path temp;
    private Path downloads;

    private FileManifest manifest;
    private DownloadRequest request;
    private DownloadManager manager;

    @BeforeEach
    void setUp() throws IOException {
        new Random(42).nextBytes(data);

        source = Files.write(root.resolve("sample.bin"), data);
        temp = root.resolve("temp");
        downloads = root.resolve("downloads");

        manifest = new ManifestBuilder(new Sha256FileHashProvider())
                .build(source, "application/octet-stream");

        request = new DownloadRequest(
                manifest.fileId(), downloads.toString()
        );
    }

    /**
     * Создаёт менеджер загрузок с имитацией трекера и пира.
     * Пир отключается после передачи указанного количества чанков.
     */
    private DownloadManager newManager(int availableChunks) {
        var tracker = mock(TrackerGateway.class);
        var transfer = mock(PeerTransfer.class);

        var peer = new PeerInfo(
                "peer",
                new PeerAddress("127.0.0.1", 6881),
                Instant.EPOCH
        );

        String id = manifest.fileId();

        when(tracker.getManifest(id))
                .thenReturn(completedFuture(manifest));

        when(tracker.getPeers(id))
                .thenReturn(completedFuture(
                        new PeerList(id, List.of(peer))
                ));

        when(transfer.requestChunk(eq(peer), eq(id), anyInt()))
                .thenAnswer(call -> {
                    int index = call.getArgument(2);
                    requested.add(index);

                    if (index >= availableChunks) {
                        return failedFuture(new ClientOperationException(
                                new OperationError(
                                        ErrorCode.SOURCE_UNAVAILABLE,
                                        "Пир отключился",
                                        true
                                )
                        ));
                    }

                    return completedFuture(chunk(index));
                });

        return new DownloadManager(
                tracker,
                new FileAssemblerFactory(temp),
                Runnable::run,
                transfer,
                Runnable::run
        );
    }

    private byte[] chunk(int index) {
        int start = index * CHUNK_SIZE_BYTES;

        return Arrays.copyOfRange(
                data,
                start,
                Math.min(start + CHUNK_SIZE_BYTES, data.length)
        );
    }

    @AfterEach
    void stop() {
        if (manager != null) {
            manager.stopAcceptingDownloads();
            manager.closeSessions();
        }
    }

    /**
     * Имитирует перезапуск клиента с сохранением файлов на диске.
     */
    private void restart() {
        stop();
        requested.clear();
        manager = newManager(manifest.chunkHashes().size());
    }

    /**
     * Прерывает загрузку после получения указанного количества
     * чанков и перезапускает менеджер.
     */
    private void interruptAndRestart(int saved) {
        manager = newManager(saved);
        manager.start(request).toCompletableFuture().join();

        var waiting = onlyTransfer();

        assertEquals(TransferState.WAITING_FOR_PEERS, waiting.state());
        assertEquals(
                (long) saved * CHUNK_SIZE_BYTES,
                waiting.verifiedBytes()
        );

        restart();
    }

    private TransferSnapshot onlyTransfer() {
        var list = manager.list().toCompletableFuture().join();

        assertEquals(1, list.size());

        return list.getFirst();
    }

    private TransferSnapshot restore() {
        manager.restorePausedDownloads(downloads)
                .toCompletableFuture().join();

        var paused = onlyTransfer();

        assertEquals(TransferState.PAUSED, paused.state());
        assertEquals(manifest.fileId(), paused.fileId());
        assertTrue(requested.isEmpty());

        return paused;
    }

    /**
     * Проверяет завершение загрузки, список запрошенных чанков,
     * целостность файла и очистку временных данных.
     */
    private void assertCompleted(List<Integer> expected) throws IOException {
        var done = onlyTransfer();

        assertEquals(TransferState.COMPLETED, done.state());
        assertEquals(expected, requested);
        assertEquals(data.length, done.verifiedBytes());
        assertEquals(-1L, Files.mismatch(source, done.localPath()));

        assertFalse(Files.exists(
                temp.resolve(manifest.fileId() + ".part")
        ));

        assertFalse(Files.exists(
                temp.resolve(manifest.fileId() + ".state")
        ));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2})
    void resumesFromFirstMissingChunkAfterRestart(int saved)
            throws IOException {

        interruptAndRestart(saved);

        var paused = restore();

        assertEquals(
                (long) saved * CHUNK_SIZE_BYTES,
                paused.verifiedBytes()
        );

        manager.resume(paused.transferId())
                .toCompletableFuture().join();

        assertCompleted(List.of(0, 1, 2).subList(saved, 3));

        restart();

        manager.restorePausedDownloads(downloads)
                .toCompletableFuture().join();

        assertTrue(manager.list().toCompletableFuture().join().isEmpty());
    }

    @Test
    void repeatedRestoreAndStartKeepOnePausedTransfer() {
        interruptAndRestart(1);

        var first = restore();
        var second = restore();

        var result = manager.start(request)
                .toCompletableFuture().join();

        manager.retryWaitingDownloads();

        assertEquals(first.transferId(), second.transferId());
        assertEquals(first.transferId(), result.transferId());
        assertEquals(TransferState.PAUSED, onlyTransfer().state());
        assertTrue(requested.isEmpty());
    }

    @Test
    void downloadsDamagedChunkAndSkipsIntactChunk() throws IOException {
        interruptAndRestart(2);

        Path part = temp.resolve(manifest.fileId() + ".part");

        // Повреждаем первый байт первого чанка.
        Files.write(
                part,
                new byte[]{(byte) (data[0] ^ 1)},
                StandardOpenOption.WRITE
        );

        var paused = restore();

        assertEquals(CHUNK_SIZE_BYTES, paused.verifiedBytes());

        manager.resume(paused.transferId())
                .toCompletableFuture().join();

        assertCompleted(List.of(0, 2));
    }

    @Test
    void startReusesSavedChunksBeforeAutomaticRestore()
            throws IOException {

        interruptAndRestart(1);

        manager.start(request).toCompletableFuture().join();

        assertCompleted(List.of(1, 2));
    }

    @Test
    void countsActualSizeOfSavedLastChunk() throws IOException {
        try (var assembler = new FileAssemblerFactory(temp)
                .create(manifest, downloads)) {

            assembler.acceptChunk(0, chunk(0));
            assembler.acceptChunk(2, chunk(2));
        }

        manager = newManager(3);

        var paused = restore();

        assertEquals(CHUNK_SIZE_BYTES + 3L, paused.verifiedBytes());

        manager.resume(paused.transferId())
                .toCompletableFuture().join();

        assertCompleted(List.of(1));
    }

    @Test
    void automaticallyResumesActiveDownloadAfterRestart()
            throws IOException {

        interruptAndRestart(1);

        manager.restoreDownloads(downloads, true)
                .toCompletableFuture().join();

        assertCompleted(List.of(1, 2));
    }

    @Test
    void keepsManuallyPausedDownloadAfterRestart() {
        manager = newManager(1);

        var transfer = manager.start(request)
                .toCompletableFuture().join();

        manager.pause(transfer.transferId())
                .toCompletableFuture().join();

        restart();

        manager.restoreDownloads(downloads, true)
                .toCompletableFuture().join();

        assertEquals(
                TransferState.PAUSED,
                onlyTransfer().state()
        );

        assertTrue(requested.isEmpty());
    }

    @Test
    void cancelledDownloadIsNotRestoredAfterRestart() {
        manager = newManager(1);

        var transfer = manager.start(request)
                .toCompletableFuture().join();

        String id = transfer.transferId();

        var cancelled = manager.cancel(id)
                .toCompletableFuture().join();

        assertEquals(TransferState.CANCELLED, cancelled.state());

        manager.removeFromList(id)
                .toCompletableFuture().join();

        assertTrue(manager.list().toCompletableFuture().join().isEmpty());

        assertFalse(Files.exists(
                temp.resolve(manifest.fileId() + ".part")
        ));

        assertFalse(Files.exists(
                temp.resolve(manifest.fileId() + ".state")
        ));

        restart();

        manager.restoreDownloads(downloads, true)
                .toCompletableFuture().join();

        assertTrue(manager.list().toCompletableFuture().join().isEmpty());
    }

    @Test
    void removingCompletedDownloadPreservesFile() throws IOException {
        manager = newManager(manifest.chunkHashes().size());

        manager.start(request).toCompletableFuture().join();

        var completed = onlyTransfer();

        assertEquals(TransferState.COMPLETED, completed.state());

        Path savedFile = completed.localPath();

        manager.removeFromList(completed.transferId())
                .toCompletableFuture().join();

        assertTrue(manager.list().toCompletableFuture().join().isEmpty());

        assertTrue(Files.exists(savedFile));
        assertEquals(-1L, Files.mismatch(source, savedFile));
    }
}