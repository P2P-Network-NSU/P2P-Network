package ru.nsu.p2p.ui.downloads;

import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.collections.transformation.SortedList;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import ru.nsu.p2p.common.model.PeerAddress;
import ru.nsu.p2p.common.transfer.TransferSnapshot;
import ru.nsu.p2p.common.transfer.TransferState;
import ru.nsu.p2p.ui.api.ApiResponses;
import ru.nsu.p2p.ui.format.DataSizeFormatters;
import java.util.HashSet;
import java.util.Set;
import java.awt.*;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Function;
import javafx.scene.Node;
import ru.nsu.p2p.common.api.TransferApi;

import static ru.nsu.p2p.ui.icons.SvgIconLoader.createIcon;

/**
 * Таблица загрузок из каталога и карточка выбранной передачи.
 * Все изменения выполняются в потоке JavaFX.
 */
final class TransfersPane extends VBox {
    private final ObservableList<TransferSnapshot> rows = FXCollections.observableArrayList();
    private final Map<String, Integer> rowById = new HashMap<>();
    private final SortedList<TransferSnapshot> sorted = new SortedList<>(rows);
    private final TableView<TransferSnapshot> table = new TableView<>(sorted);

    private final Label placeholder = new Label("Получение списка загрузок…");
    private final Label refreshError = detail();
    private final Label title = detail();
    private final Label fileId = detail();
    private final Label verified = detail();
    private final Label source = detail();
    private final Label path = detail();
    private final Label failure = detail();
    private final Button openFolder = new Button("Открыть папку", createIcon("/icons/folder.svg"));

    private final Button pauseButton = new Button();

    private static final String REMOVING = "Удаление…";

    private final Set<String> removedIds = new HashSet<>();

    private final Button removeButton = new Button(
            "Убрать из списка",
            createIcon("/icons/delete.svg")
    );

    private final Node pauseIcon = createIcon("/icons/pause.svg");
    private final Node resumeIcon = createIcon("/icons/start-sharing.svg");

    private final Map<String, String> pendingActions = new HashMap<>();

    private final Path downloadDirectory;

    TransfersPane(TransferApi transferApi, Path downloadDirectory) {
        super(12);

        this.downloadDirectory = downloadDirectory
                .toAbsolutePath()
                .normalize();

        configureTable();
        refreshError.getStyleClass().add("transfer-error");
        failure.getStyleClass().add("transfer-error");
        title.getStyleClass().add("status-label");
        path.getStyleClass().add("folder-path");

        HBox.setHgrow(title, Priority.ALWAYS);

        removeButton.managedProperty().bind(
                removeButton.visibleProperty()
        );

        removeButton.setOnAction(event -> removeSelected(transferApi));

        HBox heading = new HBox(
                title,
                pauseButton,
                openFolder,
                removeButton
        );
        heading.getStyleClass().add("file-actions");

        pauseButton.managedProperty().bind(pauseButton.visibleProperty());
        pauseButton.setOnAction(event -> togglePause(transferApi));

        openFolder.managedProperty().bind(openFolder.visibleProperty());
        openFolder.setOnAction(event -> openSelectedFolder());

        VBox card = new VBox(heading, fileId, verified, source, path, failure);
        card.getStyleClass().addAll("status-bar", "transfer-card");
        VBox.setVgrow(table, Priority.ALWAYS);
        getChildren().addAll(refreshError, table, new Separator(), card);

        table.getSelectionModel().selectedItemProperty().addListener(
                (observable, previous, current) -> showDetails(current)
        );
        showDetails(null);
    }

    /** Обновляет список, сохраняя события, пришедшие после отправки запроса. */
    void updateAll(List<TransferSnapshot> snapshots) {
        refreshError.setText("");
        placeholder.setText("Загрузок из каталога пока нет");
        merge(snapshots, null);
    }

    /** Принимает отдельное событие ядра без смены выбранной строки. */
    void updateTransfer(TransferSnapshot snapshot) {
        merge(List.of(snapshot), null);
    }

    /** Открывает указанную передачу, даже если более свежий снимок уже есть в таблице. */
    void selectTransfer(TransferSnapshot snapshot) {
        merge(List.of(snapshot), snapshot.transferId());
    }

    void showRefreshError(String message) {
        placeholder.setText("Список загрузок недоступен");
        refreshError.setText("Не удалось обновить загрузки. " + message);
    }

    private void merge(List<TransferSnapshot> snapshots, String focusId) {
        TransferSnapshot selected = table.getSelectionModel().getSelectedItem();
        boolean wasEmpty = rows.isEmpty();

        for (TransferSnapshot next : snapshots) {
            if (removedIds.contains(next.transferId())) {
                continue;
            }

            Integer index = rowById.get(next.transferId());
            if (index == null) {
                rowById.put(next.transferId(), rows.size());
                rows.add(next);
            } else if (next.revision() > rows.get(index).revision()) {
                rows.set(index, next);
            }
        }

        if (focusId != null && rowById.containsKey(focusId)) {
            int index = sorted.getViewIndex(rowById.get(focusId));
            table.getSelectionModel().clearAndSelect(index);
            table.scrollTo(index);
        } else if (selected != null) {
            int index = rowById.get(selected.transferId());
            if (table.getSelectionModel().getSelectedItem() != rows.get(index)) {
                table.getSelectionModel().clearAndSelect(sorted.getViewIndex(index));
            }
        } else if (wasEmpty && !rows.isEmpty()) {
            table.getSelectionModel().selectFirst();
        }
    }

    private void configureTable() {
        sorted.comparatorProperty().bind(table.comparatorProperty());
        table.getStyleClass().add("files-table");
        table.setPlaceholder(placeholder);
        table.setMinHeight(144);
        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_ALL_COLUMNS);

        column("Название", 260, TransferSnapshot::fileName);
        var size = column("Размер", 140, TransferSnapshot::totalBytes);
        size.setCellFactory(col -> numberCell(TransfersPane::formatSize));

        var progress = column("Прогресс", 210, Function.<TransferSnapshot>identity());
        progress.setComparator(Comparator.comparingInt(TransfersPane::percent));
        progress.setCellFactory(col -> new ProgressCell());

        var speed = column("Скорость", 140, TransferSnapshot::speedBytesPerSecond);
        speed.setCellFactory(col -> numberCell(value ->
                value > 0 ? DataSizeFormatters.formatSpeed(value) : "—"));

        column("Состояние", 180, transfer -> stateText(transfer.state()));
    }

    private <T> TableColumn<TransferSnapshot, T> column(
            String name, double width, Function<TransferSnapshot, T> value
    ) {
        TableColumn<TransferSnapshot, T> column = new TableColumn<>(name);
        column.setPrefWidth(width);
        column.setCellValueFactory(cell -> new ReadOnlyObjectWrapper<>(value.apply(cell.getValue())));
        table.getColumns().add(column);
        return column;
    }

    private static <T extends Number> TableCell<TransferSnapshot, T> numberCell(
            Function<Long, String> format
    ) {
        return new TableCell<>() {
            @Override
            protected void updateItem(T value, boolean empty) {
                super.updateItem(value, empty);
                setText(empty || value == null ? null : format.apply(value.longValue()));
                setStyle("-fx-alignment: center-right;");
            }
        };
    }

    private static int percent(TransferSnapshot transfer) {
        if (transfer.state() == TransferState.COMPLETED) {
            return 100;
        }
        if (transfer.totalBytes() <= 0) {
            return 0;
        }
        int value = (int) (100.0 * transfer.verifiedBytes() / transfer.totalBytes());
        return Math.clamp(value, 0, 99);
    }

    /** Каждая видимая ячейка переиспользует собственный индикатор. */
    private static final class ProgressCell extends TableCell<TransferSnapshot, TransferSnapshot> {
        private final ProgressBar bar = new ProgressBar();
        private final Label text = new Label();
        private final HBox box = new HBox(8, bar, text);

        ProgressCell() {
            box.setAlignment(Pos.CENTER_LEFT);
            bar.getStyleClass().add("transfer-progress");
            bar.setMinWidth(0);
            bar.setMaxWidth(Double.MAX_VALUE);
            HBox.setHgrow(bar, Priority.ALWAYS);
            text.setMinWidth(48);
            text.setAlignment(Pos.CENTER_RIGHT);
        }

        @Override
        protected void updateItem(TransferSnapshot transfer, boolean empty) {
            super.updateItem(transfer, empty);
            if (empty || transfer == null) {
                bar.setProgress(0);
                setGraphic(null);
                return;
            }

            boolean checking = transfer.state() == TransferState.VERIFYING;
            int value = percent(transfer);
            bar.setProgress(checking ? ProgressBar.INDETERMINATE_PROGRESS : value / 100.0);
            text.setText(checking ? "…" : value + "%");
            bar.setStyle(switch (transfer.state()) {
                case COMPLETED -> "-fx-accent: #219668;";
                case FAILED -> "-fx-accent: #d14343;";
                case WAITING_FOR_PEERS, SWITCHING_PEER, PAUSED -> "-fx-accent: #d28a16;";
                default -> "";
            });
            setGraphic(box);
        }
    }

    private void showDetails(TransferSnapshot transfer) {
        title.setText(transfer == null ? "Выберите загрузку в таблице" : transfer.fileName());
        fileId.setText(transfer == null ? "" : "ID файла: " + transfer.fileId());
        verified.setText(transfer == null ? "" : "Проверено: " + formatSize(transfer.verifiedBytes())
                + " из " + formatSize(transfer.totalBytes()));
        source.setText(transfer == null ? "" : "Активный источник: " + peerText(transfer));
        failure.setText(transfer == null || transfer.lastError() == null
                ? "" : "Ошибка: " + transfer.lastError().message());

        boolean saved = transfer != null && transfer.state() == TransferState.COMPLETED
                && transfer.localPath() != null;
        path.setText(saved ? "Сохранено: " + transfer.localPath() : "");
        openFolder.setVisible(
                saved && !downloadDirectory.equals(
                        transfer.localPath()
                                .toAbsolutePath()
                                .normalize()
                                .getParent()
                )
        );
        updateActionButtons(transfer);
    }

    private static Label detail() {
        Label label = new Label("");
        label.setMinWidth(0);
        label.setMaxWidth(Double.MAX_VALUE);
        label.setTextOverrun(OverrunStyle.CENTER_ELLIPSIS);
        label.visibleProperty().bind(label.textProperty().isNotEmpty());
        label.managedProperty().bind(label.visibleProperty());
        Tooltip tooltip = new Tooltip();
        tooltip.textProperty().bind(label.textProperty());
        label.setTooltip(tooltip);
        return label;
    }

    private static String peerText(TransferSnapshot transfer) {
        if (transfer.activePeer() == null) {
            return "—";
        }
        PeerAddress address = transfer.activePeer().address();
        String host = address.host();
        if (host.contains(":") && !host.startsWith("[")) {
            host = "[" + host + "]";
        }
        return host + ":" + address.port();
    }

    private static String formatSize(long bytes) {
        return bytes < 1024 ? bytes + " Б" : DataSizeFormatters.formatMiBValue(bytes) + " МиБ";
    }

    private static String stateText(TransferState state) {
        return switch (state) {
            case QUEUED -> "В очереди";
            case DOWNLOADING -> "Скачивание";
            case SWITCHING_PEER -> "Смена источника";
            case WAITING_FOR_PEERS -> "Ожидание пиров";
            case PAUSED -> "Приостановлено";
            case VERIFYING -> "Проверка файла";
            case COMPLETED -> "Завершено";
            case FAILED -> "Ошибка";
            case CANCELLED -> "Отменено";
        };
    }

    /**
     * Определяет доступность приостановки или возобновления
     * выбранной загрузки.
     */
    private static boolean canTogglePause(TransferSnapshot transfer) {
        if (transfer == null) {
            return false;
        }

        return switch (transfer.state()) {
            case QUEUED, DOWNLOADING, WAITING_FOR_PEERS,
                 SWITCHING_PEER, PAUSED -> true;
            default -> false;
        };
    }

    /**
     * Обновляет кнопку управления выбранной загрузкой
     * в зависимости от её текущего состояния.
     */
    private void updateActionButtons(TransferSnapshot transfer) {
        String pending = transfer == null
                ? null
                : pendingActions.get(transfer.transferId());

        boolean removing = REMOVING.equals(pending);

        removeButton.setVisible(transfer != null);

        removeButton.setDisable(
                transfer == null
                        || pending != null
                        || transfer.state() == TransferState.VERIFYING
        );

        if (transfer != null) {
            removeButton.setText(
                    removing
                            ? REMOVING
                            : onlyHistory(transfer)
                            ? "Убрать из списка"
                            : "Удалить загрузку"
            );
        }

        boolean visible = canTogglePause(transfer) && !removing;

        pauseButton.setVisible(visible);

        if (!visible) {
            return;
        }

        pauseButton.setDisable(pending != null);

        if (pending != null) {
            pauseButton.setText(pending);
            pauseButton.setGraphic(null);
            return;
        }

        boolean paused = transfer.state() == TransferState.PAUSED;

        pauseButton.setText(
                paused ? "Возобновить" : "Приостановить"
        );

        pauseButton.setGraphic(
                paused ? resumeIcon : pauseIcon
        );
    }

    /**
     * Определяет, достаточно ли удалить запись из истории.
     */
    private static boolean onlyHistory(TransferSnapshot transfer) {
        return transfer.state() == TransferState.COMPLETED
                || transfer.state() == TransferState.CANCELLED;
    }

    /**
     * Приостанавливает или возобновляет выбранную передачу.
     * Предотвращает повторную отправку запроса для одной загрузки.
     *
     * @param transferApi интерфейс управления передачами
     */
    private void togglePause(TransferApi transferApi) {
        TransferSnapshot transfer =
                table.getSelectionModel().getSelectedItem();

        if (!canTogglePause(transfer)) {
            return;
        }

        String id = transfer.transferId();

        boolean resume = transfer.state() == TransferState.PAUSED;

        String pending = resume
                ? "Возобновление…"
                : "Приостановка…";

        if (pendingActions.putIfAbsent(id, pending) != null) {
            return;
        }

        updateActionButtons(transfer);

        ApiResponses.request(
                () -> resume
                        ? transferApi.resume(id)
                        : transferApi.pause(id),

                (snapshot, error) -> {
                    pendingActions.remove(id);

                    if (error == null) {
                        updateTransfer(snapshot);
                    } else {
                        String action = resume
                                ? "возобновить"
                                : "приостановить";

                        new Alert(
                                Alert.AlertType.ERROR,
                                "Не удалось " + action
                                        + " загрузку «"
                                        + transfer.fileName()
                                        + "». "
                                        + ApiResponses.message(error)
                        ).show();
                    }

                    updateActionButtons(
                            table.getSelectionModel().getSelectedItem()
                    );
                }
        );
    }

    /**
     * Удаляет выбранную передачу из списка загрузок.
     * Для незавершённой передачи запрашивает подтверждение
     * удаления сохранённого прогресса.
     */
    private void removeSelected(TransferApi api) {
        TransferSnapshot transfer =
                table.getSelectionModel().getSelectedItem();

        if (transfer == null
                || transfer.state() == TransferState.VERIFYING) {
            return;
        }

        String id = transfer.transferId();

        if (pendingActions.containsKey(id)) {
            return;
        }

        if (!onlyHistory(transfer)) {
            ButtonType confirm = new ButtonType("Удалить");

            Alert dialog = new Alert(
                    Alert.AlertType.CONFIRMATION,
                    "Проверенные части файла будут удалены. "
                            + "При повторной загрузке придётся начать заново.",
                    ButtonType.CANCEL,
                    confirm
            );

            dialog.initOwner(getScene().getWindow());
            dialog.setTitle("Удаление загрузки");

            dialog.setHeaderText(
                    "Удалить загрузку «" + transfer.fileName() + "»?"
            );

            if (dialog.showAndWait().orElse(ButtonType.CANCEL) != confirm) {
                return;
            }
        }

        Integer index = rowById.get(id);

        if (index == null) {
            return;
        }

        TransferSnapshot current = rows.get(index);

        if (current.state() == TransferState.VERIFYING
                || pendingActions.putIfAbsent(id, REMOVING) != null) {
            return;
        }

        updateActionButtons(
                table.getSelectionModel().getSelectedItem()
        );

        ApiResponses.request(
                () -> onlyHistory(current)
                        ? api.removeFromList(id)
                        : api.cancel(id)
                        .thenCompose(done -> api.removeFromList(id)),

                (ignored, error) -> {
                    pendingActions.remove(id);

                    if (error == null) {
                        removeRow(id);
                    } else {
                        new Alert(
                                Alert.AlertType.ERROR,
                                "Не удалось удалить загрузку «"
                                        + transfer.fileName()
                                        + "». "
                                        + ApiResponses.message(error)
                        ).show();
                    }

                    showDetails(
                            table.getSelectionModel().getSelectedItem()
                    );
                }
        );
    }

    /**
     * Удаляет строку таблицы и пересчитывает индексы
     * оставшихся передач.
     */
    private void removeRow(String id) {
        removedIds.add(id);

        Integer index = rowById.remove(id);

        if (index == null) {
            return;
        }

        var selection = table.getSelectionModel();
        var selected = selection.getSelectedItem();

        selection.clearSelection();

        rows.remove(index.intValue());

        for (int i = index; i < rows.size(); i++) {
            rowById.put(rows.get(i).transferId(), i);
        }

        if (selected != null && !selected.transferId().equals(id)) {
            selection.select(
                    sorted.getViewIndex(
                            rowById.get(selected.transferId())
                    )
            );
        }
    }

    private void openSelectedFolder() {
        TransferSnapshot transfer =
                table.getSelectionModel().getSelectedItem();

        if (transfer == null
                || transfer.state() != TransferState.COMPLETED
                || transfer.localPath() == null) {
            return;
        }

        Path folder = transfer.localPath()
                .toAbsolutePath()
                .normalize()
                .getParent();

        openDirectory(folder, openFolder);
    }

    /**
     * Открывает указанную директорию в файловом менеджере ОС.
     * На время выполнения операции блокирует вызвавшую её кнопку.
     *
     * @param folder открываемая директория
     * @param button кнопка открытия директории
     */
    static void openDirectory(Path folder, Button button) {
        button.setDisable(true);

        ApiResponses.request(
                () -> CompletableFuture.runAsync(() -> {
                    try {
                        if (folder == null || !Files.isDirectory(folder)) {
                            throw new IOException(
                                    "Папка загрузки недоступна."
                            );
                        }

                        if (!Desktop.isDesktopSupported()
                                || !Desktop.getDesktop()
                                .isSupported(Desktop.Action.OPEN)) {
                            throw new IOException(
                                    "Открытие папки не поддерживается системой."
                            );
                        }

                        Desktop.getDesktop().open(folder.toFile());

                    } catch (IOException e) {
                        throw new CompletionException(e);
                    }
                }),
                (ignored, error) -> {
                    button.setDisable(false);

                    if (error != null) {
                        new Alert(
                                Alert.AlertType.ERROR,
                                "Не удалось открыть папку. "
                                        + ApiResponses.message(error)
                        ).show();
                    }
                }
        );
    }
}
