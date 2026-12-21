package ru.nsu.p2p.ui.files;

import javafx.beans.property.*;
import javafx.concurrent.Task;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import javafx.beans.binding.Bindings;
import javafx.collections.FXCollections;
import javafx.collections.ObservableMap;
import ru.nsu.p2p.common.api.ShareApi;
import ru.nsu.p2p.common.transfer.ShareSnapshot;
import ru.nsu.p2p.common.transfer.ShareState;

import java.awt.Desktop;
import java.io.File;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

import static ru.nsu.p2p.ui.icons.SvgIconLoader.createIcon;

import ru.nsu.p2p.ui.api.ApiResponses;
import ru.nsu.p2p.ui.format.DataSizeFormatters;

import javafx.scene.Parent;

/**
 * Экран управления локальными файлами пользователя.
 * Позволяет просматривать содержимое папки раздач,
 * добавлять и удалять файлы, получать сведения о них
 * и отслеживать состояние раздач.
 */
public class MyFilesView {
    private static final double NAME_COLUMN_WIDTH = 450;
    private static final double SIZE_COLUMN_WIDTH = 150;
    private static final double STATUS_COLUMN_WIDTH = 200;

    private final Stage stage;
    private final Path sharedDirectory;
    private final Parent root;

    private final TableView<SharedFileItem> files = new TableView<>();
    private final Label statusLabel = new Label("Выберите файл в таблице");

    private final Label fileSizeLabel = new Label();
    private final Label shareStateLabel = new Label();
    private final Label activeUploadsLabel = new Label();

    private final Button toggleShareButton =
            new Button("Начать раздачу");

    private final Button openFolderButton = new Button("Открыть папку");
    private final Button addFileButton = new Button("Добавить файл...");
    private final Button deleteButton = new Button("Удалить файл");
    private final Button refreshButton = new Button("Обновить");

    private final SharedFilesService sharedFilesService;
    private final ShareApi shareApi;
    private final Label shareMessageLabel = new Label();
    private final ObservableMap<String, ShareSnapshot> sharesByName =
            FXCollections.observableHashMap();

    private final BooleanProperty shareOperationRunning =
            new SimpleBooleanProperty(false);

    private boolean sharingEnabled;
    private boolean sharingPending;
    private boolean fileDialogOpen;
    private boolean trackerOffline;

    private String localStatus = "Ожидание подключения";

    private final VBox statusBar = new VBox();

    private final Executor fileExecutor;
    private final BooleanProperty fileOperationRunning =
            new SimpleBooleanProperty(false);

    /**
     * Создаёт экран локальных файлов и запускает загрузку
     * содержимого папки раздач.
     *
     * @param stage родительское окно для диалогов
     * @param sharedFilesService сервис работы с локальными файлами
     * @param fileExecutor исполнитель фоновых файловых операций
     * @param shareApi интерфейс управления раздачами
     */
    public MyFilesView(
            Stage stage, SharedFilesService sharedFilesService, Executor fileExecutor, ShareApi shareApi
    ) {
        this.stage = stage;
        this.sharedFilesService = sharedFilesService;
        this.sharedDirectory = sharedFilesService.getDirectory();
        this.fileExecutor = fileExecutor;
        this.shareApi = shareApi;
        this.root = createView();
    }

    /**
     * Возвращает корневой элемент экрана локальных файлов.
     *
     * @return корневой элемент интерфейса
     */
    public Parent getView() {
        return root;
    }

    /**
     * Повторно считывает содержимое папки раздач
     * и обновляет таблицу локальных файлов.
     */
    public void refreshFiles() {
        loadFiles(true);
    }

    /**
     * Проверяет, выполняется ли файловая операция.
     *
     * @return {@code true}, если файловая операция ещё не завершена
     */
    public boolean isFileOperationRunning() {
        return fileOperationRunning.get();
    }

    /**
     * Обновляет состояния локальных файлов при потере
     * соединения с трекером.
     * Сохраняет уже запущенные раздачи.
     */
    public void trackerDisconnected() {
        trackerOffline = true;
        sharingPending = false;

        shareMessageLabel.setText("");
        setLocalStatus("Ожидание подключения");
    }

    /**
     * Настраивает сетевую раздачу после запуска клиента
     * или восстановления соединения с трекером.
     *
     * @param enabled доступна ли сетевая раздача
     */
    public void initializeSharing(boolean enabled) {
        if (enabled && !trackerOffline
                && (sharingEnabled || sharingPending)) {
            return;
        }

        trackerOffline = false;
        sharingPending = enabled;

        if (!enabled) {
            sharingEnabled = false;
            setLocalStatus("Только локально");
            return;
        }

        startSharingIfReady();
    }

    /**
     * Запускает публикацию файлов после завершения
     * текущих локальных операций.
     */
    private void startSharingIfReady() {
        if (!sharingPending || fileDialogOpen || isFileOperationRunning()
                || shareOperationRunning.get()) {
            return;
        }

        sharingPending = false;
        sharingEnabled = true;

        setLocalStatus("Ожидает публикации");
        loadFiles(false);
    }

    /**
     * Выполняет действие с файловым диалогом,
     * откладывая первоначальную публикацию файлов.
     */
    private void runFileDialog(Runnable action) {
        fileDialogOpen = true;

        try {
            action.run();
        } finally {
            fileDialogOpen = false;
            startSharingIfReady();
        }
    }

    /**
     * Обновляет состояние файлов, для которых ядро
     * ещё не предоставило сведения о раздаче.
     */
    private void setLocalStatus(String text) {
        localStatus = text;
        files.refresh();
        updateShareDetails();
    }

    /**
     * Сканирует папку раздач и публикует обнаруженные файлы
     * при наличии подключения к трекеру.
     */
    private void refreshShares() {
        if (!sharingEnabled || trackerOffline || sharingPending
                || shareOperationRunning.get()) {
            return;
        }

        shareOperationRunning.set(true);
        setLocalStatus("Подготовка…");
        shareMessageLabel.setText("Подготовка файлов к публикации…");

        ApiResponses.request(shareApi::refreshShares, (shares, error) -> {
            if (error == null) {
                shares.forEach(this::saveShare);
            }

            if (trackerOffline || sharingPending) {
                updateShareDetails();
            } else if (error != null) {
                setLocalStatus("Нет подтверждения");

                shareMessageLabel.setText(
                        "Ошибка публикации. " + ApiResponses.message(error)
                                + " Нажмите «Обновить» для повторной попытки."
                );
            } else {
                setLocalStatus("Только локально");
                shareMessageLabel.setText("");
            }

            finishShareOperation();
        });
    }

    /**
     * Завершает текущую операцию с раздачами и запускает
     * отложенную публикацию при необходимости.
     */
    private void finishShareOperation() {
        shareOperationRunning.set(false);
        startSharingIfReady();
    }

    /**
     * Сохраняет актуальный снимок раздачи.
     * Игнорирует устаревшие состояния той же сессии.
     */
    private void saveShare(ShareSnapshot share) {
        ShareSnapshot previous = sharesByName.get(share.fileName());

        if (previous != null
                && previous.shareId().equals(share.shareId())
                && previous.revision() > share.revision()) {
            return;
        }

        sharesByName.put(share.fileName(), share);
    }

    /**
     * Обрабатывает событие изменения состояния раздачи.
     *
     * @param share новый снимок раздачи
     */
    public void showShare(ShareSnapshot share) {
        if (!sharingEnabled) {
            return;
        }

        saveShare(share);
        updateShareDetails();
    }

    private Parent createView() {
        configureTable();
        configureFileDetails();
        configureActions();
        configureSharing();

        files.getSelectionModel().selectedItemProperty()
                .addListener((observable, oldItem, selectedItem) ->
                        showFileDetails(selectedItem)
                );

        loadFiles(false);

        return createLayout();
    }

    private void configureTable() {
        // Таблица
        files.getStyleClass().add("files-table");
        files.setColumnResizePolicy(
                TableView.CONSTRAINED_RESIZE_POLICY_ALL_COLUMNS
        );

        TableColumn<SharedFileItem, String> nameColumn = new TableColumn<>("Название");
        TableColumn<SharedFileItem, Number> sizeColumn = new TableColumn<>("Размер, МиБ");
        TableColumn<SharedFileItem, ShareState> statusColumn = new TableColumn<>("Состояние");

        // Фабрики значений
        nameColumn.setCellValueFactory(cellData ->
                new ReadOnlyStringWrapper(cellData.getValue().getName())
        );

        sizeColumn.setCellValueFactory(cellData ->
                new ReadOnlyLongWrapper(cellData.getValue().getSize())
        );

        statusColumn.setCellValueFactory(cellData ->
                Bindings.valueAt(
                        sharesByName,
                        cellData.getValue().getName()
                ).map(ShareSnapshot::state)
        );

        // Фабрика ячейки
        sizeColumn.setCellFactory(column -> new TableCell<>() {
            @Override
            protected void updateItem(Number bytes, boolean empty) {
                super.updateItem(bytes, empty);

                if (empty || bytes == null) {
                    setText(null);
                    setStyle("");
                } else {
                    setText(DataSizeFormatters.formatMiBValue(bytes.longValue()));
                    setStyle("-fx-alignment: center-right;");
                }
            }
        });

        statusColumn.setCellFactory(column -> new TableCell<>() {
            @Override
            protected void updateItem(ShareState state, boolean empty) {
                super.updateItem(state, empty);

                if (empty || state == null) {
                    setText(empty ? null : localStatus);
                    setStyle(empty
                            ? ""
                            : "-fx-alignment: center; -fx-text-fill: #d69e2e;");
                    return;
                }

                String color = switch (state) {
                    case PREPARING -> "#ecc94b";
                    case SHARING -> trackerOffline ? "#dd8a23" : "#48bb78";
                    case STOPPED -> "#a0aec0";
                    case FAILED -> "#f56565";
                };

                setText(formatShareState(state));
                setStyle("-fx-text-fill: " + color + "; -fx-alignment: center;");
            }
        });

        nameColumn.setPrefWidth(NAME_COLUMN_WIDTH);
        sizeColumn.setPrefWidth(SIZE_COLUMN_WIDTH);
        statusColumn.setPrefWidth(STATUS_COLUMN_WIDTH);

        files.getColumns().add(nameColumn);
        files.getColumns().add(sizeColumn);
        files.getColumns().add(statusColumn);
    }

    private void configureFileDetails() {
        fileSizeLabel.managedProperty().bind(
                fileSizeLabel.textProperty().isNotEmpty()
        );

        shareStateLabel.managedProperty().bind(
                shareStateLabel.textProperty().isNotEmpty()
        );

        activeUploadsLabel.managedProperty().bind(
                activeUploadsLabel.textProperty().isNotEmpty()
        );

        shareMessageLabel.visibleProperty().bind(
                shareMessageLabel.textProperty().isNotEmpty()
        );

        shareMessageLabel.managedProperty().bind(
                shareMessageLabel.visibleProperty()
        );

        statusLabel.getStyleClass().add("status-label");

        HBox selectedFileActions = new HBox(toggleShareButton);

        selectedFileActions.visibleProperty().bind(
                files.getSelectionModel().selectedItemProperty().isNotNull()
        );

        selectedFileActions.managedProperty().bind(
                selectedFileActions.visibleProperty()
        );

        statusLabel.setMinWidth(0);
        statusLabel.setMaxWidth(Double.MAX_VALUE);

        Tooltip fileNameTooltip = new Tooltip();

        fileNameTooltip.textProperty().bind(
                statusLabel.textProperty()
        );

        statusLabel.setTooltip(fileNameTooltip);

        HBox.setHgrow(statusLabel, Priority.ALWAYS);

        selectedFileActions.setMinWidth(Region.USE_PREF_SIZE);

        HBox heading = new HBox(
                10,
                statusLabel,
                selectedFileActions
        );

        heading.setAlignment(Pos.CENTER_LEFT);

        statusBar.getChildren().setAll(
                heading,
                fileSizeLabel,
                shareStateLabel,
                activeUploadsLabel,
                shareMessageLabel
        );
        statusBar.setMinHeight(Region.USE_PREF_SIZE);

        selectedFileActions.getStyleClass().add("file-actions");
        statusBar.getStyleClass().add("status-bar");
    }

    private void configureActions() {
        var busy = fileOperationRunning.or(shareOperationRunning);

        deleteButton.disableProperty().bind(
                files.getSelectionModel().selectedItemProperty().isNull()
                        .or(busy)
        );

        refreshButton.disableProperty().bind(busy);
        addFileButton.disableProperty().bind(busy);
        openFolderButton.disableProperty().bind(fileOperationRunning);

        toggleShareButton.disableProperty().bind(busy);

        deleteButton.setOnAction(event ->
                runFileDialog(this::deleteSelectedFile)
        );

        addFileButton.setOnAction(event ->
                runFileDialog(this::chooseAndCopyFile)
        );
        openFolderButton.setOnAction(event -> openSharedFolder());
        refreshButton.setOnAction(event -> refreshFiles());

        openFolderButton.setGraphic(createIcon("/icons/folder.svg"));
        addFileButton.setGraphic(createIcon("/icons/add.svg"));
        deleteButton.setGraphic(createIcon("/icons/delete.svg"));
        refreshButton.setGraphic(createIcon("/icons/refresh.svg"));
    }

    /**
     * Проверяет доступность управления выбранной раздачей.
     */
    private boolean canControlShare(ShareSnapshot share) {
        return share != null && (share.state() == ShareState.SHARING
                || (share.state() == ShareState.STOPPED && !trackerOffline));
    }

    private void configureSharing() {
        toggleShareButton.setOnAction(event -> {
            SharedFileItem selected =
                    files.getSelectionModel().getSelectedItem();

            if (selected == null) {
                return;
            }

            ShareSnapshot share = sharesByName.get(selected.getName());

            if (!canControlShare(share)) {
                return;
            }

            boolean isSharing = share.state() == ShareState.SHARING;

            shareOperationRunning.set(true);

            ApiResponses.request(
                    () -> isSharing
                            ? shareApi.stopShare(share.shareId())
                            : shareApi.resumeShare(share.shareId()),
                    (updatedShare, error) -> {
                        if (error == null) {
                            showShare(updatedShare);
                            shareMessageLabel.setText("");
                        } else if (!sharingPending && (isSharing || !trackerOffline)) {
                            shareMessageLabel.setText(
                                    "Ошибка раздачи. " + ApiResponses.message(error)
                            );
                        }

                        finishShareOperation();
                    }
            );
        });
    }

    private void loadFiles(boolean showCount) {
        runFileTask(
                "Не удалось прочитать папку раздач",
                sharedFilesService::listFileItems,
                items -> {
                    SharedFileItem selected =
                            files.getSelectionModel().getSelectedItem();

                    files.getItems().setAll(items);
                    files.getSelectionModel().clearSelection();

                    if (!showCount && selected != null) {
                        items.stream()
                                .filter(item -> item.getName().equals(selected.getName()))
                                .findFirst()
                                .ifPresent(item -> files.getSelectionModel().select(item));
                    }

                    if (showCount) {
                        statusLabel.setText(
                                "Список файлов обновлён (" + items.size() + ")"
                        );
                    }

                    refreshShares();
                }
        );
    }

    private Parent createLayout() {
        // Объекты окна
        Label myFilesLabel = new Label("Мои файлы");
        Label myFolderLabel = new Label("Папка: " + sharedDirectory);

        HBox fileActions = new HBox(
                openFolderButton,
                addFileButton,
                deleteButton,
                refreshButton
        );
        VBox myFilesView = new VBox(
                myFilesLabel,
                myFolderLabel,
                fileActions,
                files,
                new Separator(),
                statusBar
        );

        myFilesView.getStyleClass().add("my-files-view");
        fileActions.getStyleClass().add("file-actions");
        myFilesLabel.getStyleClass().add("screen-title");
        myFolderLabel.getStyleClass().add("folder-path");


        files.setMinHeight(0);

        // Если в вертикальном контейнере появится дополнительное место, отдаем его списку files
        VBox.setVgrow(files, Priority.ALWAYS);
        myFilesView.setAlignment(Pos.TOP_LEFT);

        return myFilesView;
    }

    private void openSharedFolder() {
        runFileTask("Не удалось открыть проводник",
                () -> {
                    if (!Desktop.isDesktopSupported()
                            || !Desktop.getDesktop().isSupported(Desktop.Action.OPEN)) {
                        throw new UnsupportedOperationException(
                                "Открытие папки не поддерживается системой."
                        );
                    }
                    Desktop.getDesktop().open(sharedDirectory.toFile());
                    return null;
                },
                ignored -> {});
    }

    private void chooseAndCopyFile() {
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Выбери файл");
        File file = chooser.showOpenDialog(stage);

        if (file == null) {
            return;
        }

        addFileButton.setText("Копирование…");

        runFileTask("Не удалось скопировать файл",
                () -> sharedFilesService.copyFile(file.toPath()),
                copied -> {
                    files.getItems().add(copied);
                    files.getSelectionModel().clearSelection();

                    statusLabel.setText(
                            "Добавлен: " + copied.getName()
                                    + ". Размер - " + copied.getSize() + " байт."
                    );

                    refreshShares();
                });
    }

    private void deleteSelectedFile() {
        // getSelectionModel() - объект, который управляет выделением строк
        // getSelectedIndex() - номер выбранной строки. Нумерация с 0. Если нет выбора - -1
        SharedFileItem selected = files.getSelectionModel().getSelectedItem();

        if (selected == null) {
            return;
        }

        ShareSnapshot share = sharesByName.get(selected.getName());

        if (sharingEnabled && (share == null
                || share.state() != ShareState.STOPPED)) {
            Alert alert = new Alert(Alert.AlertType.WARNING);
            alert.initOwner(stage);
            alert.setHeaderText("Невозможно удалить файл");
            alert.setContentText(
                    share == null
                            ? "Сначала обновите список раздач."
                            : "Сначала остановите раздачу файла."
            );
            alert.show();
            return;
        }

        File file = selected.file();

        if (file != null) {
            Alert confirmation = new Alert(Alert.AlertType.CONFIRMATION);
            confirmation.initOwner(stage);
            confirmation.setTitle("Удаление файла");
            confirmation.setHeaderText(
                    "Удалить «" + file.getName() + "» из папки раздачи?"
            );
            confirmation.setContentText(
                    "Файл будет удалён без перемещения в корзину."
            );

            ButtonType answer = confirmation.showAndWait()
                    .orElse(ButtonType.CANCEL);

            if (answer != ButtonType.OK) {
                return;
            }
            runFileTask("Не удалось удалить файл",
                    () -> {
                        sharedFilesService.deleteFile(file.getName());
                        return null;
                    },
                    ignored -> files.getItems().removeIf(item -> item.file().equals(file)));
        }
        // В ДАЛЬНЕЙШЕМ ОПОВЕЩАТЬ ЯДРО ОБ УДАЛЕНИИ ФАЙЛА
        // FLAG_CHECK_LATER
    }

    private void showFileDetails(SharedFileItem selectedItem) {
        if (selectedItem == null) {
            statusLabel.setText("Выберите файл в таблице");
            shareStateLabel.setText("");
            fileSizeLabel.setText("");
            activeUploadsLabel.setText("");
            statusBar.getStyleClass().remove("card");
            return;
        }

        statusLabel.setText(selectedItem.getName());
        fileSizeLabel.setText("Размер: " + DataSizeFormatters.formatMiBValue(selectedItem.getSize()) + " МиБ");
        updateShareDetails();

        if (!statusBar.getStyleClass().contains("card")) {
            statusBar.getStyleClass().add("card");
        }
    }

    /**
     * Выполняет файловую операцию в фоновом потоке.
     * На время выполнения блокирует повторный запуск файловых операций.
     * При успешном завершении передаёт результат обработчику
     * в потоке JavaFX, при ошибке отображает предупреждение.
     *
     * @param <T> тип результата файловой операции
     * @param errorTitle заголовок сообщения об ошибке
     * @param operation выполняемая файловая операция
     * @param onSuccess обработчик успешного завершения
     */
    private <T> void runFileTask(
            String errorTitle, Callable<T> operation, Consumer<T> onSuccess
    ) {
        if (isFileOperationRunning()) {
            return;
        }

        Task<T> task = new Task<>() {
            @Override
            protected T call() throws Exception {
                return operation.call();
            }
        };

        task.setOnSucceeded(event -> {
            try {
                onSuccess.accept(task.getValue());
            } finally {
                finishFileTask();
            }
        });

        task.setOnFailed(event -> {
            finishFileTask();
            Throwable error = task.getException();
            String message = error instanceof FileAlreadyExistsException exists
                    ? "Файл уже есть в папке: " + exists.getFile()
                    : error.getMessage();

            Alert alert = new Alert(Alert.AlertType.WARNING);
            alert.initOwner(stage);
            alert.setHeaderText(errorTitle);
            alert.setContentText(message);
            alert.show();
        });

        fileOperationRunning.set(true);
        fileExecutor.execute(task);
    }

    private void finishFileTask() {
        addFileButton.setText("Добавить файл...");
        fileOperationRunning.set(false);

        startSharingIfReady();
    }

    private void updateShareDetails() {
        SharedFileItem selected =
                files.getSelectionModel().getSelectedItem();

        if (selected == null) {
            return;
        }

        ShareSnapshot share = sharesByName.get(selected.getName());

        boolean canControl = canControlShare(share);

        toggleShareButton.setVisible(canControl);
        toggleShareButton.setManaged(canControl);

        if (share == null) {
            shareStateLabel.setText("Состояние: " + localStatus);
            activeUploadsLabel.setText("");
            return;
        }

        shareStateLabel.setText(
                "Состояние: " + formatShareState(share.state())
        );

        activeUploadsLabel.setText(
                "Активных передач: " + share.activeUploadCount()
        );

        boolean isSharing = share.state() == ShareState.SHARING;

        toggleShareButton.setText(
                isSharing ? "Остановить раздачу" : "Начать раздачу"
        );

        toggleShareButton.setGraphic(
                createIcon(isSharing
                        ? "/icons/stop-sharing.svg"
                        : "/icons/start-sharing.svg")
        );
    }

    private String formatShareState(ShareState state) {
        return switch (state) {
            case PREPARING -> trackerOffline
                    ? "Ожидание подключения"
                    : "Подготовка…";

            case SHARING -> trackerOffline
                    ? "Раздаётся напрямую"
                    : "Раздаётся";

            case STOPPED -> "Остановлена";
            case FAILED -> "Ошибка";
        };
    }
}
