package ru.nsu.p2p.client.download;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.nsu.p2p.client.file.ChunkAssembler;
import ru.nsu.p2p.client.file.ChunkAssemblerFactory;
import ru.nsu.p2p.client.peer.PeerTransfer;
import ru.nsu.p2p.client.tracker.TrackerGateway;
import ru.nsu.p2p.common.error.ClientOperationException;
import ru.nsu.p2p.common.error.ErrorCode;
import ru.nsu.p2p.common.error.OperationError;
import ru.nsu.p2p.common.model.FileManifest;
import ru.nsu.p2p.common.model.PeerAddress;
import ru.nsu.p2p.common.model.PeerInfo;
import ru.nsu.p2p.common.model.PeerList;
import ru.nsu.p2p.common.protocol.ProtocolRules;
import ru.nsu.p2p.common.transfer.DownloadRequest;
import ru.nsu.p2p.common.transfer.TransferSnapshot;
import ru.nsu.p2p.common.transfer.TransferState;
import ru.nsu.p2p.common.utils.HashUtils;

class DownloadManagerTest {

    @Test
    void getAndListReflectSessionChangesAfterRegistration() {
        var manager = new DownloadManager(
            mock(TrackerGateway.class),
            mock(ChunkAssemblerFactory.class),
            Runnable::run,
            mock(PeerTransfer.class),
            Runnable::run
        );
        var manifest = new FileManifest(
            "file-1", "book.txt", 3, ProtocolRules.CHUNK_SIZE_BYTES,
            List.of("chunk-hash"), "text/plain"
        );
        var session = new DownloadSession(
            "transfer-1", manifest, mock(ChunkAssembler.class)
        );

        manager.register(session);

        var initial = manager.get("transfer-1").toCompletableFuture().join();
        assertEquals(TransferState.QUEUED, initial.state());

        session.waitingForPeers();

        var current = manager.get("transfer-1").toCompletableFuture().join();
        assertEquals(TransferState.WAITING_FOR_PEERS, current.state());
        assertEquals(initial.revision() + 1, current.revision());
        assertEquals(List.of(current), manager.list().toCompletableFuture().join());
    }

    @Test
    void startRegistersQueuedSessionAfterManifestArrives(@TempDir Path downloads)
        throws IOException {
        var tracker = mock(TrackerGateway.class);
        var factory = mock(ChunkAssemblerFactory.class);
        var assembler = mock(ChunkAssembler.class);
        var tasks = new ArrayDeque<Runnable>();
        var peerTransfer = mock(PeerTransfer.class);
        var manager = new DownloadManager(
            tracker, factory, Runnable::run, peerTransfer, tasks::addLast
        );

        var manifest = new FileManifest(
            "file-1", "book.txt", 3, ProtocolRules.CHUNK_SIZE_BYTES,
            List.of("chunk-hash"), "text/plain"
        );
        var manifestReply = new CompletableFuture<FileManifest>();
        when(tracker.getManifest("file-1")).thenReturn(manifestReply);
        when(factory.create(manifest, downloads)).thenReturn(assembler);

        var request = new DownloadRequest("file-1", downloads.toString());
        var started = manager.start(request).toCompletableFuture();

        assertFalse(started.isDone());
        assertTrue(manager.list().toCompletableFuture().join().isEmpty());
        verifyNoInteractions(factory);

        manifestReply.complete(manifest);

        var queued = started.join();
        assertEquals(TransferState.QUEUED, queued.state());
        assertEquals("file-1", queued.fileId());
        assertEquals("book.txt", queued.fileName());
        assertFalse(queued.transferId().isBlank());
        assertEquals(queued, manager.get(queued.transferId()).toCompletableFuture().join());
        assertEquals(List.of(queued), manager.list().toCompletableFuture().join());

        verify(tracker, never()).getPeers(anyString());
        assertEquals(1, tasks.size());

        when(tracker.getPeers("file-1"))
            .thenReturn(CompletableFuture.completedFuture(
                new PeerList("file-1", List.of())
            ));

        tasks.removeFirst().run();

        var current = manager.get(queued.transferId()).toCompletableFuture().join();
        assertEquals(TransferState.WAITING_FOR_PEERS, current.state());
        assertEquals(TransferState.QUEUED, queued.state());
        assertNull(current.lastError());
        verifyNoInteractions(peerTransfer);
    }

    @Test
    void startDownloadsFromTrackerPeerAndExposesCompletedSnapshot(@TempDir Path downloads)
        throws IOException {
        var tracker = mock(TrackerGateway.class);
        var factory = mock(ChunkAssemblerFactory.class);
        var assembler = mock(ChunkAssembler.class);
        var transfer = mock(PeerTransfer.class);
        var tasks = new ArrayDeque<Runnable>();
        var manager = new DownloadManager(
            tracker, factory, Runnable::run, transfer, tasks::addLast
        );

        byte[] content = {10, 20, 30};
        String fileId = HashUtils.computeSha256(content);
        var manifest = new FileManifest(
            fileId, "book.bin", content.length, ProtocolRules.CHUNK_SIZE_BYTES,
            List.of(fileId), "application/octet-stream"
        );
        var peer = new PeerInfo(
            "peer-a", new PeerAddress("127.0.0.1", 6881), Instant.EPOCH
        );
        Path savedFile = downloads.resolve("book (1).bin");

        when(tracker.getManifest(fileId))
            .thenReturn(CompletableFuture.completedFuture(manifest));
        when(factory.create(manifest, downloads)).thenReturn(assembler);
        when(tracker.getPeers(fileId))
            .thenReturn(CompletableFuture.completedFuture(
                new PeerList(fileId, List.of(peer))
            ));
        when(transfer.requestChunk(peer, fileId, 0))
            .thenReturn(CompletableFuture.completedFuture(content));

        var stored = new AtomicBoolean(false);
        when(assembler.isComplete()).thenAnswer(call -> stored.get());
        when(assembler.acceptChunk(0, content)).thenAnswer(call -> {
            stored.set(true);
            return true;
        });
        when(assembler.finish()).thenReturn(savedFile);

        var request = new DownloadRequest(fileId, downloads.toString());
        var queued = manager.start(request).toCompletableFuture().join();
        assertEquals(TransferState.QUEUED, queued.state());

        tasks.removeFirst().run();

        var completed = manager.get(queued.transferId()).toCompletableFuture().join();
        assertEquals(TransferState.COMPLETED, completed.state());
        assertEquals(content.length, completed.verifiedBytes());
        assertEquals(savedFile, completed.localPath());
        assertNull(completed.activePeer());
        assertNull(completed.lastError());
        verify(transfer).requestChunk(peer, fileId, 0);
        verify(assembler).finish();
    }

    @Test
    void interruptStopsPendingPeerLookupBeforeAnyChunkIsRequested(@TempDir Path downloads)
        throws Exception {
        var tracker = mock(TrackerGateway.class);
        var factory = mock(ChunkAssemblerFactory.class);
        var assembler = mock(ChunkAssembler.class);
        var transfer = mock(PeerTransfer.class);

        var manifest = new FileManifest(
            "file-1", "book.txt", 3, ProtocolRules.CHUNK_SIZE_BYTES,
            List.of("chunk-hash"), "text/plain"
        );
        var lookupStarted = new CountDownLatch(1);
        var pendingPeers = new CompletableFuture<PeerList>();

        when(tracker.getManifest(manifest.fileId()))
            .thenReturn(CompletableFuture.completedFuture(manifest));
        when(factory.create(manifest, downloads)).thenReturn(assembler);
        when(tracker.getPeers(manifest.fileId())).thenAnswer(call -> {
            lookupStarted.countDown();
            return pendingPeers;
        });

        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var manager = new DownloadManager(
                tracker, factory, Runnable::run, transfer, workers
            );

            try {
                var request = new DownloadRequest(manifest.fileId(), downloads.toString());
                var queued = manager.start(request).toCompletableFuture()
                    .get(2, TimeUnit.SECONDS);

                assertTrue(lookupStarted.await(2, TimeUnit.SECONDS),
                    "Менеджер не запросил список пиров");

                workers.shutdownNow();

                assertTrue(workers.awaitTermination(2, TimeUnit.SECONDS),
                    "Рабочая задача продолжает ждать ответа трекера");
                assertTrue(pendingPeers.isCancelled());

                var snapshot = manager.get(queued.transferId()).toCompletableFuture().join();
                assertEquals(ErrorCode.CANCELED, snapshot.lastError().code());
                assertEquals(0L, snapshot.verifiedBytes());
                verifyNoInteractions(transfer);
                verify(assembler, never()).finish();
            } finally {
                pendingPeers.cancel(true);
            }
        }
    }

    @Test
    void closeSessionsAttemptsEveryAssemblerAndPreservesBothErrors() {
        var manager = new DownloadManager(
            mock(TrackerGateway.class),
            mock(ChunkAssemblerFactory.class),
            Runnable::run,
            mock(PeerTransfer.class),
            Runnable::run
        );
        var manifest = new FileManifest(
            "file-1", "book.txt", 3, ProtocolRules.CHUNK_SIZE_BYTES,
            List.of("chunk-hash"), "text/plain"
        );

        var firstAssembler = mock(ChunkAssembler.class);
        var secondAssembler = mock(ChunkAssembler.class);
        manager.register(new DownloadSession("transfer-1", manifest, firstAssembler));
        manager.register(new DownloadSession("transfer-2", manifest, secondAssembler));

        var firstError = new ClientOperationException(
            new OperationError(ErrorCode.IO_ERROR, "Ошибка закрытия первого файла", false)
        );
        var secondError = new ClientOperationException(
            new OperationError(ErrorCode.IO_ERROR, "Ошибка закрытия второго файла", false)
        );
        doThrow(firstError).when(firstAssembler).close();
        doThrow(secondError).when(secondAssembler).close();

        var thrown = assertThrows(ClientOperationException.class, manager::closeSessions);

        verify(firstAssembler).close();
        verify(secondAssembler).close();
        assertEquals(1, thrown.getSuppressed().length);
        assertEquals(
            Set.of(firstError, secondError),
            Set.of(thrown, thrown.getSuppressed()[0])
        );
    }

    @Test
    void pauseStopsActiveDownloadAndIgnoresLateChunk(
        @TempDir Path downloads
    ) throws Exception {
        var tracker = mock(TrackerGateway.class);
        var factory = mock(ChunkAssemblerFactory.class);
        var assembler = mock(ChunkAssembler.class);
        var transfer = mock(PeerTransfer.class);

        var manifest = new FileManifest(
            "file-1",
            "book.bin",
            3,
            ProtocolRules.CHUNK_SIZE_BYTES,
            List.of("hash-0"),
            "application/octet-stream"
        );

        var peer = new PeerInfo(
            "peer-a",
            new PeerAddress("127.0.0.1", 6881),
            Instant.EPOCH
        );

        var requestSent = new CountDownLatch(1);
        var pendingChunk = new CompletableFuture<byte[]>();

        when(tracker.getManifest(manifest.fileId()))
            .thenReturn(CompletableFuture.completedFuture(manifest));

        when(factory.create(manifest, downloads))
            .thenReturn(assembler);

        when(tracker.getPeers(manifest.fileId()))
            .thenReturn(CompletableFuture.completedFuture(
                new PeerList(manifest.fileId(), List.of(peer))
            ));

        when(transfer.requestChunk(peer, manifest.fileId(), 0))
            .thenAnswer(call -> {
                requestSent.countDown();
                return pendingChunk;
            });

        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var manager = new DownloadManager(
                tracker,
                factory,
                Runnable::run,
                transfer,
                workers
            );

            try {
                var request = new DownloadRequest(
                    manifest.fileId(),
                    downloads.toString()
                );

                var queued = manager.start(request)
                    .toCompletableFuture()
                    .get(2, TimeUnit.SECONDS);

                assertTrue(requestSent.await(2, TimeUnit.SECONDS));

                var paused = manager.pause(queued.transferId())
                    .toCompletableFuture()
                    .get(2, TimeUnit.SECONDS);

                assertEquals(TransferState.PAUSED, paused.state());
                assertEquals(queued.transferId(), paused.transferId());
                assertEquals(0L, paused.verifiedBytes());
                assertNull(paused.activePeer());
                assertNull(paused.lastError());

                // Пир ответил уже после подтверждения паузы.
                pendingChunk.complete(new byte[] {1, 2, 3});

                var current = manager.get(queued.transferId())
                    .toCompletableFuture()
                    .join();

                assertEquals(paused, current);

                verify(assembler, never())
                    .acceptChunk(anyInt(), any(byte[].class));

                verify(assembler, never()).finish();
                verify(assembler, never()).close();
                verify(assembler, never()).cancel();

            } finally {
                pendingChunk.cancel(true);
                workers.shutdownNow();
            }
        }
    }

    @Test
    void pauseBeforeExecutionPreventsNetworkRequests(
        @TempDir Path downloads
    ) throws Exception {
        var tracker = mock(TrackerGateway.class);
        var factory = mock(ChunkAssemblerFactory.class);
        var assembler = mock(ChunkAssembler.class);
        var transfer = mock(PeerTransfer.class);

        var tasks = new ArrayDeque<Runnable>();

        var manager = new DownloadManager(
            tracker,
            factory,
            Runnable::run,
            transfer,
            tasks::addLast
        );

        var manifest = new FileManifest(
            "file-1",
            "book.bin",
            3,
            ProtocolRules.CHUNK_SIZE_BYTES,
            List.of("hash-0"),
            "application/octet-stream"
        );

        when(tracker.getManifest(manifest.fileId()))
            .thenReturn(CompletableFuture.completedFuture(manifest));

        when(factory.create(manifest, downloads))
            .thenReturn(assembler);

        var queued = manager.start(
            new DownloadRequest(manifest.fileId(), downloads.toString())
        ).toCompletableFuture().join();

        assertEquals(1, tasks.size());

        var paused = manager.pause(queued.transferId())
            .toCompletableFuture()
            .get(2, TimeUnit.SECONDS);

        assertEquals(TransferState.PAUSED, paused.state());

        // Исполнитель добрался до уже остановленной задачи.
        tasks.removeFirst().run();

        verify(tracker, never()).getPeers(anyString());
        verifyNoInteractions(transfer);

        assertEquals(
            paused,
            manager.get(queued.transferId()).toCompletableFuture().join()
        );
    }

    @Test
    void resumeContinuesFromNextChunkWithFreshPeerList(
        @TempDir Path downloads
    ) throws Exception {
        var tracker = mock(TrackerGateway.class);
        var factory = mock(ChunkAssemblerFactory.class);
        var assembler = mock(ChunkAssembler.class);
        var transfer = mock(PeerTransfer.class);

        byte[] firstChunk = new byte[ProtocolRules.CHUNK_SIZE_BYTES];
        byte[] lastChunk = {10, 20, 30};

        var manifest = new FileManifest(
            "file-1",
            "book.bin",
            (long) firstChunk.length + lastChunk.length,
            ProtocolRules.CHUNK_SIZE_BYTES,
            List.of("hash-0", "hash-1"),
            "application/octet-stream"
        );

        var firstPeer = new PeerInfo(
            "peer-a",
            new PeerAddress("127.0.0.1", 6881),
            Instant.EPOCH
        );

        var secondPeer = new PeerInfo(
            "peer-b",
            new PeerAddress("127.0.0.1", 6882),
            Instant.EPOCH
        );

        var pendingChunk = new CompletableFuture<byte[]>();
        var secondChunkRequested = new CountDownLatch(1);
        var complete = new AtomicBoolean(false);

        Path savedFile = downloads.resolve("book.bin");

        when(tracker.getManifest(manifest.fileId()))
            .thenReturn(CompletableFuture.completedFuture(manifest));

        when(factory.create(manifest, downloads))
            .thenReturn(assembler);

        when(tracker.getPeers(manifest.fileId()))
            .thenReturn(CompletableFuture.completedFuture(
                new PeerList(manifest.fileId(), List.of(firstPeer))
            ))
            .thenReturn(CompletableFuture.completedFuture(
                new PeerList(manifest.fileId(), List.of(secondPeer))
            ));

        when(transfer.requestChunk(firstPeer, manifest.fileId(), 0))
            .thenReturn(CompletableFuture.completedFuture(firstChunk));

        when(transfer.requestChunk(firstPeer, manifest.fileId(), 1))
            .thenAnswer(call -> {
                secondChunkRequested.countDown();
                return pendingChunk;
            });

        when(transfer.requestChunk(secondPeer, manifest.fileId(), 1))
            .thenReturn(CompletableFuture.completedFuture(lastChunk));

        when(assembler.isComplete())
            .thenAnswer(call -> complete.get());

        when(assembler.acceptChunk(0, firstChunk))
            .thenReturn(true);

        when(assembler.acceptChunk(1, lastChunk))
            .thenAnswer(call -> {
                complete.set(true);
                return true;
            });

        when(assembler.finish()).thenReturn(savedFile);

        try (var workers = Executors.newSingleThreadExecutor()) {
            var manager = new DownloadManager(
                tracker,
                factory,
                Runnable::run,
                transfer,
                workers
            );

            try {
                var request = new DownloadRequest(
                    manifest.fileId(),
                    downloads.toString()
                );

                var started = manager.start(request)
                    .toCompletableFuture()
                    .get(2, TimeUnit.SECONDS);

                String transferId = started.transferId();

                assertTrue(
                    secondChunkRequested.await(2, TimeUnit.SECONDS)
                );

                var paused = manager.pause(transferId)
                    .toCompletableFuture()
                    .get(2, TimeUnit.SECONDS);

                assertEquals(TransferState.PAUSED, paused.state());
                assertEquals(firstChunk.length, paused.verifiedBytes());

                var resumed = manager.resume(transferId)
                    .toCompletableFuture()
                    .get(2, TimeUnit.SECONDS);

                assertEquals(TransferState.QUEUED, resumed.state());
                assertEquals(transferId, resumed.transferId());
                assertEquals(firstChunk.length, resumed.verifiedBytes());

                // Дожидаемся завершения ранее поставленной задачи.
                workers.submit(() -> {}).get(2, TimeUnit.SECONDS);

                var completed = manager.get(transferId)
                    .toCompletableFuture()
                    .join();

                assertEquals(TransferState.COMPLETED, completed.state());

                assertEquals(
                    manifest.sizeBytes(),
                    completed.verifiedBytes()
                );

                assertEquals(savedFile, completed.localPath());

                verify(tracker, times(1))
                    .getManifest(manifest.fileId());

                verify(tracker, times(2))
                    .getPeers(manifest.fileId());

                verify(factory, times(1))
                    .create(manifest, downloads);

                verify(transfer, never())
                    .requestChunk(secondPeer, manifest.fileId(), 0);

                verify(transfer, times(1))
                    .requestChunk(secondPeer, manifest.fileId(), 1);

                verify(assembler, times(1)).finish();

            } finally {
                pendingChunk.cancel(true);
                workers.shutdownNow();
            }
        }
    }

    @Test
    void concurrentResumeSchedulesOnlyOneAttempt(
        @TempDir Path downloads
    ) throws Exception {
        var tracker = mock(TrackerGateway.class);
        var factory = mock(ChunkAssemblerFactory.class);
        var assembler = mock(ChunkAssembler.class);
        var transfer = mock(PeerTransfer.class);

        var tasks = new ConcurrentLinkedQueue<Runnable>();

        var manager = new DownloadManager(
            tracker,
            factory,
            Runnable::run,
            transfer,
            tasks::add
        );

        var manifest = new FileManifest(
            "file-1",
            "book.bin",
            3,
            ProtocolRules.CHUNK_SIZE_BYTES,
            List.of("hash-0"),
            "application/octet-stream"
        );

        when(tracker.getManifest(manifest.fileId()))
            .thenReturn(CompletableFuture.completedFuture(manifest));

        when(factory.create(manifest, downloads))
            .thenReturn(assembler);

        var queued = manager.start(
            new DownloadRequest(manifest.fileId(), downloads.toString())
        ).toCompletableFuture().join();

        String transferId = queued.transferId();

        var paused = manager.pause(transferId)
            .toCompletableFuture()
            .get(2, TimeUnit.SECONDS);

        assertEquals(TransferState.PAUSED, paused.state());

        // Убираем первоначальную остановленную попытку.
        tasks.remove().run();

        assertTrue(tasks.isEmpty());

        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);

        Callable<TransferSnapshot> resume = () -> {
            ready.countDown();

            if (!start.await(2, TimeUnit.SECONDS)) {
                throw new AssertionError("Не получен сигнал старта");
            }

            return manager.resume(transferId)
                .toCompletableFuture()
                .get(2, TimeUnit.SECONDS);
        };

        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(resume);
            var second = executor.submit(resume);

            try {
                assertTrue(ready.await(2, TimeUnit.SECONDS));
            } finally {
                start.countDown();
            }

            var firstResult = first.get(2, TimeUnit.SECONDS);
            var secondResult = second.get(2, TimeUnit.SECONDS);

            assertEquals(TransferState.QUEUED, firstResult.state());
            assertEquals(TransferState.QUEUED, secondResult.state());

            assertEquals(firstResult, secondResult);
            assertEquals(paused.revision() + 1, firstResult.revision());
        }

        assertEquals(1, tasks.size());

        verify(tracker, times(1)).getManifest(manifest.fileId());
        verify(factory, times(1)).create(manifest, downloads);

        verify(tracker, never()).getPeers(anyString());
        verifyNoInteractions(transfer);
    }

    @Test
    void retryCompletesWaitingDownloadWhenPeerReturns(
        @TempDir Path downloads
    ) throws IOException {
        var tracker = mock(TrackerGateway.class);
        var factory = mock(ChunkAssemblerFactory.class);
        var assembler = mock(ChunkAssembler.class);
        var transfer = mock(PeerTransfer.class);

        var tasks = new ArrayDeque<Runnable>();

        var manager = new DownloadManager(
            tracker,
            factory,
            Runnable::run,
            transfer,
            tasks::addLast
        );

        byte[] content = {10, 20, 30};
        String fileId = HashUtils.computeSha256(content);

        var manifest = new FileManifest(
            fileId,
            "book.bin",
            content.length,
            ProtocolRules.CHUNK_SIZE_BYTES,
            List.of(fileId),
            "application/octet-stream"
        );

        var peer = new PeerInfo(
            "peer-a",
            new PeerAddress("127.0.0.1", 6881),
            Instant.EPOCH
        );

        when(tracker.getManifest(fileId))
            .thenReturn(CompletableFuture.completedFuture(manifest));

        when(factory.create(manifest, downloads))
            .thenReturn(assembler);

        when(tracker.getPeers(fileId))
            .thenReturn(CompletableFuture.completedFuture(
                new PeerList(fileId, List.of())
            ))
            .thenReturn(CompletableFuture.completedFuture(
                new PeerList(fileId, List.of(peer))
            ));

        when(transfer.requestChunk(peer, fileId, 0))
            .thenReturn(CompletableFuture.completedFuture(content));

        var stored = new AtomicBoolean(false);

        when(assembler.isComplete())
            .thenAnswer(call -> stored.get());

        when(assembler.acceptChunk(0, content))
            .thenAnswer(call -> {
                stored.set(true);
                return true;
            });

        when(assembler.finish())
            .thenReturn(downloads.resolve("book.bin"));

        var request = new DownloadRequest(
            fileId,
            downloads.toString()
        );

        var started = manager.start(request)
            .toCompletableFuture()
            .join();

        String transferId = started.transferId();

        // Первая попытка. Пиров нет.
        tasks.removeFirst().run();

        var waiting = manager.get(transferId)
            .toCompletableFuture()
            .join();

        assertEquals(
            TransferState.WAITING_FOR_PEERS,
            waiting.state()
        );

        assertTrue(tasks.isEmpty());
        verifyNoInteractions(transfer);

        // Имитируем два срабатывания планировщика.
        manager.retryWaitingDownloads();
        manager.retryWaitingDownloads();

        assertEquals(1, tasks.size());

        // Вторая попытка. Пир вернулся.
        tasks.removeFirst().run();

        var completed = manager.get(transferId)
            .toCompletableFuture()
            .join();

        assertEquals(TransferState.COMPLETED, completed.state());
        assertEquals(transferId, completed.transferId());
        assertEquals(content.length, completed.verifiedBytes());

        verify(tracker).getManifest(fileId);
        verify(tracker, times(2)).getPeers(fileId);
        verify(factory).create(manifest, downloads);
        verify(assembler).acceptChunk(0, content);
        verify(assembler).finish();

        // Завершённую загрузку повторно не запускаем.
        manager.retryWaitingDownloads();

        assertTrue(tasks.isEmpty());
    }

    private record WaitingDownload(
        DownloadManager manager,
        String transferId,
        TrackerGateway tracker,
        PeerTransfer transfer,
        ArrayDeque<Runnable> tasks
    ) {}

    private WaitingDownload createWaitingDownload(Path downloads)
        throws IOException {
        var tracker = mock(TrackerGateway.class);
        var factory = mock(ChunkAssemblerFactory.class);
        var assembler = mock(ChunkAssembler.class);
        var transfer = mock(PeerTransfer.class);

        var tasks = new ArrayDeque<Runnable>();

        var manager = new DownloadManager(
            tracker,
            factory,
            Runnable::run,
            transfer,
            tasks::addLast
        );

        var manifest = new FileManifest(
            "file-1",
            "book.bin",
            3,
            ProtocolRules.CHUNK_SIZE_BYTES,
            List.of("hash-0"),
            "application/octet-stream"
        );

        when(tracker.getManifest(manifest.fileId()))
            .thenReturn(CompletableFuture.completedFuture(manifest));

        when(factory.create(manifest, downloads))
            .thenReturn(assembler);

        when(tracker.getPeers(manifest.fileId()))
            .thenReturn(CompletableFuture.completedFuture(
                new PeerList(manifest.fileId(), List.of())
            ));

        var request = new DownloadRequest(
            manifest.fileId(),
            downloads.toString()
        );

        var started = manager.start(request)
            .toCompletableFuture()
            .join();

        tasks.removeFirst().run();

        var waiting = manager.get(started.transferId())
            .toCompletableFuture()
            .join();

        assertEquals(
            TransferState.WAITING_FOR_PEERS,
            waiting.state()
        );

        return new WaitingDownload(
            manager,
            started.transferId(),
            tracker,
            transfer,
            tasks
        );
    }

    @Test
    void retryDoesNotRestartManuallyPausedDownload(
        @TempDir Path downloads
    ) throws IOException {
        var fixture = createWaitingDownload(downloads);

        var manager = fixture.manager();
        var transferId = fixture.transferId();

        var paused = manager.pause(transferId)
            .toCompletableFuture()
            .join();

        assertEquals(TransferState.PAUSED, paused.state());

        manager.retryWaitingDownloads();
        manager.retryWaitingDownloads();

        assertTrue(fixture.tasks().isEmpty());

        var current = manager.get(transferId)
            .toCompletableFuture()
            .join();

        assertEquals(paused, current);

        verify(fixture.tracker()).getPeers(anyString());
        verifyNoInteractions(fixture.transfer());
    }

    @Test
    void retryDoesNotScheduleAttemptsAfterShutdownStarted(
        @TempDir Path downloads
    ) throws IOException {
        var fixture = createWaitingDownload(downloads);

        var manager = fixture.manager();
        var transferId = fixture.transferId();

        var waiting = manager.get(transferId)
            .toCompletableFuture()
            .join();

        manager.stopAcceptingDownloads();

        manager.retryWaitingDownloads();

        assertTrue(fixture.tasks().isEmpty());

        var current = manager.get(transferId)
            .toCompletableFuture()
            .join();

        assertEquals(waiting, current);

        verify(fixture.tracker()).getPeers(anyString());
        verifyNoInteractions(fixture.transfer());
    }

    @Test
    void retryRejectedDuringShutdownDoesNotFailSession()
        throws Exception {

        var tracker = mock(TrackerGateway.class);
        var factory = mock(ChunkAssemblerFactory.class);
        var assembler = mock(ChunkAssembler.class);
        var transfer = mock(PeerTransfer.class);

        var submissionStarted = new CountDownLatch(1);
        var allowRejection = new CountDownLatch(1);

        Executor rejectingExecutor = task -> {
            submissionStarted.countDown();

            try {
                if (!allowRejection.await(5, TimeUnit.SECONDS)) {
                    throw new AssertionError(
                        "Тест не разрешил отклонение задачи"
                    );
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError(e);
            }

            throw new RejectedExecutionException(
                "Исполнитель остановлен"
            );
        };

        var manager = new DownloadManager(
            tracker,
            factory,
            Runnable::run,
            transfer,
            rejectingExecutor
        );

        var manifest = new FileManifest(
            "file-1",
            "book.bin",
            3,
            ProtocolRules.CHUNK_SIZE_BYTES,
            List.of("hash-0"),
            "application/octet-stream"
        );

        var session = new DownloadSession(
            "transfer-1",
            manifest,
            assembler
        );

        session.waitingForPeers();
        manager.register(session);

        var waiting = session.snapshot();

        try (var workers = Executors.newSingleThreadExecutor()) {
            var retry = workers.submit(
                manager::retryWaitingDownloads
            );

            try {
                assertTrue(
                    submissionStarted.await(3, TimeUnit.SECONDS),
                    "Менеджер не передал попытку исполнителю"
                );

                assertEquals(
                    TransferState.QUEUED,
                    session.snapshot().state()
                );

                manager.stopAcceptingDownloads();

            } finally {
                allowRejection.countDown();
            }

            retry.get(3, TimeUnit.SECONDS);
        }

        var snapshot = session.snapshot();

        assertFalse(snapshot.state() == TransferState.FAILED);
        assertNull(snapshot.lastError());

        assertEquals(
            waiting.verifiedBytes(),
            snapshot.verifiedBytes()
        );

        verifyNoInteractions(tracker, transfer);

        // Повторный запуск после остановки запрещён.
        manager.retryWaitingDownloads();

        assertEquals(snapshot, session.snapshot());
    }
}
