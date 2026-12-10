package ru.nsu.p2p.demo;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;
import ru.nsu.p2p.common.api.CatalogApi;
import ru.nsu.p2p.common.api.ClientEvents;
import ru.nsu.p2p.common.api.ClientLifecycle;
import ru.nsu.p2p.common.api.PeerDownloadApi;
import ru.nsu.p2p.common.api.ShareApi;
import ru.nsu.p2p.common.api.TransferApi;
import ru.nsu.p2p.common.client.ClientSettings;
import ru.nsu.p2p.common.client.ClientStatusSnapshot;
import ru.nsu.p2p.common.client.ConnectionState;
import ru.nsu.p2p.common.error.ClientOperationException;
import ru.nsu.p2p.common.error.ErrorCode;
import ru.nsu.p2p.common.error.OperationError;
import ru.nsu.p2p.common.event.ClientEventListener;
import ru.nsu.p2p.common.event.Subscription;
import ru.nsu.p2p.common.model.CatalogEntry;
import ru.nsu.p2p.common.model.CatalogPage;
import ru.nsu.p2p.common.model.CatalogQuery;
import ru.nsu.p2p.common.model.FileManifest;
import ru.nsu.p2p.common.model.PeerAddress;
import ru.nsu.p2p.common.model.PeerInfo;
import ru.nsu.p2p.common.model.PeerList;
import ru.nsu.p2p.common.protocol.ProtocolRules;
import ru.nsu.p2p.common.transfer.DownloadRequest;
import ru.nsu.p2p.common.transfer.PublishRequest;
import ru.nsu.p2p.common.transfer.ShareSnapshot;
import ru.nsu.p2p.common.transfer.ShareState;
import ru.nsu.p2p.common.transfer.TransferSnapshot;
import ru.nsu.p2p.common.transfer.TransferState;

public final class DemoClient implements CatalogApi, TransferApi, ShareApi,
        ClientLifecycle, ClientEvents, PeerDownloadApi, AutoCloseable {

    private static final CatalogEntry NOTES = new CatalogEntry(
        "demo-notes", "Конспект", "Пример файла в каталоге", "notes.pdf",
        524_288, "application/pdf", 1
    );
    private static final CatalogEntry GUIDE = new CatalogEntry(
        "demo-guide", "Инструкция", "Пример текстового файла", "guide.txt",
        32_768, "text/plain", 1
    );
    private static final List<CatalogEntry> CATALOG = List.of(
            NOTES,
            GUIDE,
            new CatalogEntry(
                    "demo-quic", "Шпаргалка по QUIC", "Потоки, TLS и восстановление потерь",
                    "quic-cheatsheet.pdf", 286_720, "application/pdf", 1
            ),
            new CatalogEntry(
                    "demo-unix", "Каналы и фильтры UNIX", "Примеры для практикума по ОС",
                    "unix-pipes.pdf", 412_672, "application/pdf", 1
            ),
            new CatalogEntry(
                    "demo-slides", "Слайды к защите", "Архитектура и сценарии P2P Network",
                    "p2p-slides.pdf", 936_960, "application/pdf", 1
            ),
            new CatalogEntry(
                    "demo-topology", "Схема сети", "Трекер и прямые соединения между пирами",
                    "network-topology.png", 217_088, "image/png", 1
            ),
            new CatalogEntry(
                    "demo-layout", "Макет каталога", "Поиск, таблица файлов и панель описания",
                    "catalog-layout.png", 819_200, "image/png", 1
            ),
            new CatalogEntry(
                    "demo-icons", "Иконки интерфейса", "Набор SVG для меню и кнопок",
                    "ui-icons.zip", 103_424, "application/zip", 1
            ),
            new CatalogEntry(
                    "demo-javafx", "Примеры JavaFX", "Таблицы, формы и обработчики событий",
                    "javafx-examples.zip", 443_392, "application/zip", 1
            ),
            new CatalogEntry(
                    "demo-schedule", "Расписание сессии", "Даты экзаменов и аудитории",
                    "exam-schedule.csv", 12_288, "text/csv", 1
            ),
            new CatalogEntry(
                    "demo-config", "Настройки клиента", "Пример конфигурации для локальной сети",
                    "client-settings.json", 2_048, "application/json", 1
            ),
            new CatalogEntry(
                    "demo-testing", "Чеклист демо", "Поиск, пустая выдача и ошибка запроса",
                    "demo-checklist.txt", 6_144, "text/plain", 1
            )
    );
    private static final String INITIAL_TRANSFER_ID = "demo-transfer";
    private static final String INITIAL_SHARE_ID = "demo-share";
    private static final long TRANSFER_STEP_MILLIS = 2_000;

    private final DemoMode mode;
    private final PeerInfo demoPeer = new PeerInfo(
        "demo-peer", new PeerAddress("192.0.2.10", 6881), Instant.now()
    );
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(
        Thread.ofPlatform().daemon().name("p2p-demo").factory()
    );
    private final Map<String, TransferSnapshot> transfers = new LinkedHashMap<>();
    private final Map<String, ShareSnapshot> shares = new LinkedHashMap<>();
    private final List<ClientEventListener> listeners = new ArrayList<>();
    private final Set<CompletableFuture<?>> pending = new LinkedHashSet<>();
    private ClientStatusSnapshot status =
        new ClientStatusSnapshot(0, ConnectionState.STOPPED, false, null);
    private boolean closed;

    public DemoClient(DemoMode mode) {
        this.mode = Objects.requireNonNull(mode);
        transfers.put(INITIAL_TRANSFER_ID, newTransfer(INITIAL_TRANSFER_ID, NOTES));
        shares.put(INITIAL_SHARE_ID, new ShareSnapshot(
            INITIAL_SHARE_ID, GUIDE.fileId(), 0, GUIDE.originalName(),
            ShareState.SHARING, 0, 0, 0, null
        ));
    }

    @Override
    public synchronized CompletionStage<Void> start(ClientSettings settings) {
        if (closed || status.trackerConnectionState() != ConnectionState.STOPPED) {
            return CompletableFuture.failedFuture(
                failure(ErrorCode.INVALID_STATE, "Демоклиент уже запущен или закрыт")
            );
        }

        updateStatus(ConnectionState.CONNECTING);
        return schedule(mode.delayMillis(), () -> {
            updateStatus(ConnectionState.ONLINE);
            if (mode != DemoMode.ERROR) {
                simulateTransfer(transfers.get(INITIAL_TRANSFER_ID));
                emit(listener -> listener.onShareUpdated(shares.get(INITIAL_SHARE_ID)));
            }
            return null;
        });
    }

    @Override
    public synchronized CompletionStage<ClientStatusSnapshot> getStatus() {
        return CompletableFuture.completedFuture(status);
    }

    @Override
    public synchronized CompletionStage<Void> shutdown() {
        if (!closed) {
            closed = true;
            worker.shutdownNow();
            updateStatus(ConnectionState.STOPPED);
            listeners.clear();
            for (CompletableFuture<?> future : pending) {
                future.completeExceptionally(stopped());
            }
            pending.clear();
        }
        return CompletableFuture.completedFuture(null);
    }

    @Override
    public void close() {
        shutdown();
    }

    @Override
    public synchronized Subscription subscribe(ClientEventListener listener) {
        Objects.requireNonNull(listener);
        if (closed) {
            throw stopped();
        }
        listeners.add(listener);
        return () -> removeListener(listener);
    }

    @Override
    public CompletionStage<CatalogPage> search(CatalogQuery query) {
        return reply(() -> {
            if (query == null || query.offset() < 0 || query.limit() < 1) {
                throw failure(ErrorCode.INVALID_ARGUMENT, "Неверные параметры каталога");
            }
            String text = Objects.toString(query.text(), "").strip().toLowerCase(Locale.ROOT);
            List<CatalogEntry> found = CATALOG.stream()
                .filter(entry -> entry.title().toLowerCase(Locale.ROOT).contains(text)
                    || entry.originalName().toLowerCase(Locale.ROOT).contains(text))
                .toList();
            int from = (int) Math.min(query.offset(), found.size());
            int to = (int) Math.min((long) from + query.limit(), found.size());
            return new CatalogPage(
                    List.copyOf(found.subList(from, to)),
                    to < found.size() ? to : 0,
                    found.size()
            );
        });
    }

    @Override
    public CompletionStage<FileManifest> getManifest(String fileId) {
        return reply(() -> {
            CatalogEntry file = requireFile(fileId);
            return new FileManifest(
                file.fileId(), file.originalName(), file.sizeBytes(), ProtocolRules.CHUNK_SIZE_BYTES,
                List.of("0".repeat(64)), file.mediaType()
            );
        });
    }

    @Override
    public CompletionStage<PeerList> getPeers(String fileId) {
        return reply(() -> new PeerList(requireFile(fileId).fileId(), List.of(demoPeer)));
    }

    @Override
    public CompletionStage<TransferSnapshot> start(DownloadRequest request) {
        return reply(() -> {
            if (request == null) {
                throw failure(ErrorCode.INVALID_ARGUMENT, "Укажите файл для загрузки");
            }
            TransferSnapshot transfer = newTransfer(
                UUID.randomUUID().toString(), requireFile(request.fileId())
            );
            transfers.put(transfer.transferId(), transfer);
            emit(listener -> listener.onTransferUpdated(transfer));
            simulateTransfer(transfer);
            return transfer;
        });
    }

    @Override
    public CompletionStage<TransferSnapshot> pause(String transferId) {
        return reply(() -> {
            TransferSnapshot transfer = requireTransfer(transferId);
            if (transfer.state() != TransferState.QUEUED
                    && transfer.state() != TransferState.DOWNLOADING) {
                throw failure(ErrorCode.INVALID_STATE, "Эту загрузку нельзя приостановить");
            }
            return updateTransfer(transfer, TransferState.PAUSED, transfer.verifiedBytes());
        });
    }

    @Override
    public CompletionStage<TransferSnapshot> resume(String transferId) {
        return reply(() -> {
            TransferSnapshot transfer = requireTransfer(transferId);
            if (transfer.state() != TransferState.PAUSED) {
                throw failure(ErrorCode.INVALID_STATE, "Загрузка должна быть на паузе");
            }
            TransferSnapshot queued = updateTransfer(
                transfer, TransferState.QUEUED, transfer.verifiedBytes()
            );
            simulateTransfer(queued);
            return queued;
        });
    }

    @Override
    public CompletionStage<TransferSnapshot> cancel(String transferId) {
        return reply(() -> {
            TransferSnapshot transfer = requireTransfer(transferId);
            if (transfer.state() == TransferState.COMPLETED) {
                throw failure(ErrorCode.INVALID_STATE, "Загрузка уже завершена");
            }
            if (transfer.state() == TransferState.CANCELLED) {
                return transfer;
            }
            return updateTransfer(transfer, TransferState.CANCELLED, transfer.verifiedBytes());
        });
    }

    @Override
    public CompletionStage<TransferSnapshot> get(String transferId) {
        return reply(() -> requireTransfer(transferId));
    }

    @Override
    public CompletionStage<List<TransferSnapshot>> list() {
        return reply(() -> List.copyOf(transfers.values()));
    }

    @Override
    public CompletionStage<String> saveCopy(String transferId, Path targetPath) {
        return CompletableFuture.failedFuture(
            failure(ErrorCode.INVALID_STATE, "Сохранение файла доступно в сетевом режиме")
        );
    }

    @Override
    public CompletionStage<ShareSnapshot> publish(PublishRequest request) {
        return reply(() -> {
            if (request == null || request.localPath() == null
                    || request.localPath().getFileName() == null) {
                throw failure(ErrorCode.INVALID_ARGUMENT, "Укажите файл для раздачи");
            }
            return addShare(UUID.randomUUID().toString(), request.localPath().getFileName().toString());
        });
    }

    @Override
    public CompletionStage<ShareSnapshot> shareDownloaded(String transferId) {
        return reply(() -> {
            TransferSnapshot transfer = requireTransfer(transferId);
            if (transfer.state() != TransferState.COMPLETED) {
                throw failure(ErrorCode.INVALID_STATE, "Сначала дождитесь завершения загрузки");
            }
            return addShare(transfer.fileId(), transfer.fileName());
        });
    }

    @Override
    public CompletionStage<ShareSnapshot> stopShare(String shareId) {
        return reply(() -> {
            ShareSnapshot share = shares.get(shareId);
            if (share == null) {
                throw failure(ErrorCode.NOT_FOUND, "Раздача не найдена");
            }
            return saveShare(new ShareSnapshot(
                share.shareId(), share.fileId(), share.revision() + 1, share.fileName(),
                ShareState.STOPPED, share.uploadedBytes(), 0, 0, null
            ));
        });
    }

    @Override
    public CompletionStage<ShareSnapshot> resumeShare(String shareId) {
        return reply(() -> {
            ShareSnapshot share = shares.get(shareId);
            if (share == null) {
                throw failure(ErrorCode.NOT_FOUND, "Раздача не найдена");
            }
            if (share.state() == ShareState.SHARING) {
                return share;
            }
            if (share.state() != ShareState.STOPPED) {
                throw failure(ErrorCode.INVALID_STATE, "Раздача должна быть остановлена");
            }

            return saveShare(new ShareSnapshot(
                    share.shareId(), share.fileId(), share.revision() + 1, share.fileName(),
                    ShareState.SHARING, share.uploadedBytes(), 0, 0, null
            ));
        });
    }

    @Override
    public CompletionStage<List<ShareSnapshot>> refreshShares() {
        return listShares();
    }

    @Override
    public CompletionStage<List<ShareSnapshot>> listShares() {
        return reply(() -> List.copyOf(shares.values()));
    }

    @Override
    public CompletionStage<Path> download(PeerAddress peer, String fileName, Path directory) {
        return CompletableFuture.failedFuture(
            failure(ErrorCode.INVALID_STATE, "Прямая загрузка доступна в сетевом режиме")
        );
    }

    private <T> CompletionStage<T> reply(Supplier<T> action) {
        return schedule(mode.delayMillis(), () -> {
            if (mode == DemoMode.ERROR) {
                throw failure(ErrorCode.TRACKER_UNAVAILABLE, "Демонстрационная ошибка API");
            }
            return action.get();
        });
    }

    private synchronized <T> CompletionStage<T> schedule(long delayMillis, Supplier<T> action) {
        if (closed) {
            return CompletableFuture.failedFuture(stopped());
        }
        CompletableFuture<T> result = new CompletableFuture<>();
        pending.add(result);
        worker.schedule(() -> {
            try {
                result.complete(runWhileOpen(action));
            } catch (RuntimeException error) {
                result.completeExceptionally(error);
            } finally {
                removePending(result);
            }
        }, delayMillis, TimeUnit.MILLISECONDS);
        return result;
    }

    private synchronized <T> T runWhileOpen(Supplier<T> action) {
        if (closed) {
            throw stopped();
        }
        return action.get();
    }

    private synchronized void removePending(CompletableFuture<?> future) {
        pending.remove(future);
    }

    private synchronized void removeListener(ClientEventListener listener) {
        listeners.remove(listener);
    }

    private void updateStatus(ConnectionState state) {
        status = new ClientStatusSnapshot(status.revision() + 1, state, false, null);
        ClientStatusSnapshot snapshot = status;
        emit(listener -> listener.onClientStatusUpdated(snapshot));
    }

    private void emit(Consumer<ClientEventListener> event) {
        for (ClientEventListener listener : List.copyOf(listeners)) {
            try {
                event.accept(listener);
            } catch (RuntimeException error) {
                System.err.println("Ошибка обработчика демособытия: " + error.getMessage());
            }
        }
    }

    private static CatalogEntry requireFile(String fileId) {
        return CATALOG.stream()
            .filter(file -> file.fileId().equals(fileId))
            .findFirst()
            .orElseThrow(() -> failure(ErrorCode.NOT_FOUND, "Файл не найден в демокаталоге"));
    }

    private TransferSnapshot requireTransfer(String transferId) {
        TransferSnapshot transfer = transfers.get(transferId);
        if (transfer == null) {
            throw failure(ErrorCode.NOT_FOUND, "Загрузка не найдена");
        }
        return transfer;
    }

    private static TransferSnapshot newTransfer(String id, CatalogEntry file) {
        return new TransferSnapshot(
            id, 0, file.fileId(), file.originalName(), TransferState.QUEUED,
            file.sizeBytes(), 0, 0, null, null, null
        );
    }

    private void simulateTransfer(TransferSnapshot queued) {
        schedule(TRANSFER_STEP_MILLIS, () -> {
            if (transfers.get(queued.transferId()) == queued) {
                long halfway = Math.max(queued.verifiedBytes(), queued.totalBytes() / 2);
                TransferSnapshot active = updateTransfer(queued, TransferState.DOWNLOADING, halfway);
                schedule(TRANSFER_STEP_MILLIS, () -> {
                    if (transfers.get(active.transferId()) == active) {
                        updateTransfer(active, TransferState.COMPLETED, active.totalBytes());
                    }
                    return null;
                });
            }
            return null;
        });
    }

    private TransferSnapshot updateTransfer(TransferSnapshot old, TransferState state, long bytes) {
        boolean active = state == TransferState.DOWNLOADING;
        TransferSnapshot next = new TransferSnapshot(
            old.transferId(), old.revision() + 1, old.fileId(), old.fileName(), state,
            old.totalBytes(), bytes, active ? 131_072 : 0, active ? demoPeer : null, null, null
        );
        transfers.put(next.transferId(), next);
        emit(listener -> listener.onTransferUpdated(next));
        return next;
    }

    private ShareSnapshot addShare(String fileId, String fileName) {
        return saveShare(new ShareSnapshot(
            UUID.randomUUID().toString(), fileId, 0, fileName, ShareState.SHARING, 0, 0, 0, null
        ));
    }

    private ShareSnapshot saveShare(ShareSnapshot share) {
        shares.put(share.shareId(), share);
        emit(listener -> listener.onShareUpdated(share));
        return share;
    }

    private static ClientOperationException stopped() {
        return failure(ErrorCode.CANCELED, "Демоклиент остановлен");
    }

    private static ClientOperationException failure(ErrorCode code, String message) {
        return new ClientOperationException(new OperationError(code, message, false));
    }
}
