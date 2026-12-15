package ru.nsu.p2p.ui.files;

import javafx.beans.property.*;
import javafx.concurrent.Task;
import javafx.geometry.Pos;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Label;
import javafx.scene.control.Separator;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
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

    private final Label sizeFileLabel = new Label();
    private final Label statusFileLabel = new Label();
    private final Label countUploadsFileLabel = new Label();

    private final Button replaceStatusFileUploadButton =
            new Button("Начать раздачу");

    private final Button openFolderButton = new Button("Открыть папку");
    private final Button addFileButton = new Button("Добавить файл...");
    private final Button deleteButton = new Button("Удалить файл");
    private final Button refreshButton = new Button("Обновить");

    private final SharedFilesService sharedFilesService;
    private final ShareApi shareApi;
    private final Label shareStatus = new Label("Запуск клиента…");
    private final ObservableMap<String, ShareSnapshot> sharesByName =
            FXCollections.observableHashMap();

    private final BooleanProperty shareOperationRunning =
            new SimpleBooleanProperty(true);

    private boolean sharingEnabled;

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
     * Настраивает доступность сетевой раздачи после запуска клиента.
     *
     * @param enabled доступна ли раздача файлов
     */
    public void initializeSharing(boolean enabled) {
        sharingEnabled = enabled;

        if (enabled) {
            refreshShares();
        } else {
            shareOperationRunning.set(false);
            shareStatus.setText("Сетевая раздача отключена");
        }
    }

    /**
     * Сканирует папку раздач и публикует обнаруженные файлы.
     */
    private void refreshShares() {
        if (!sharingEnabled) {
            return;
        }

        shareOperationRunning.set(true);
        shareStatus.setText("Подготовка файлов к публикации…");

        ApiResponses.request(shareApi::refreshShares, (shares, error) -> {
            shareOperationRunning.set(false);

            if (error != null) {
                shareStatus.setText(
                        "Ошибка публикации. " + ApiResponses.message(error)
                );
                return;
            }

            shares.forEach(this::saveShare);
            updateShareDetails();

            shareStatus.setText("");
        });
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

                if (empty) {
                    setText(null);
                    setStyle("");
                } else if (state == null) {
                    setText("—");
                    setStyle("-fx-alignment: center;");
                } else {
                    switch (state) {
                        case PREPARING -> {
                            setText("Подготовка...");
                            setStyle("-fx-text-fill: #ecc94b; -fx-alignment: center;"); // Желтый
                        }
                        case SHARING -> {
                            setText("Раздаётся");
                            setStyle("-fx-text-fill: #48bb78; -fx-alignment: center;"); // Зеленый
                        }
                        case STOPPED -> {
                            setText("Остановлен");
                            setStyle("-fx-text-fill: #a0aec0; -fx-alignment: center;"); // Серый
                        }
                        case FAILED -> {
                            setText("Ошибка");
                            setStyle("-fx-text-fill: #f56565; -fx-alignment: center;"); // Красный
                        }
                    }
                }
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
        sizeFileLabel.managedProperty().bind(
                sizeFileLabel.textProperty().isNotEmpty()
        );

        statusFileLabel.managedProperty().bind(
                statusFileLabel.textProperty().isNotEmpty()
        );

        countUploadsFileLabel.managedProperty().bind(
                countUploadsFileLabel.textProperty().isNotEmpty()
        );

        statusLabel.getStyleClass().add("status-label");

        // Button openFileButton = new Button("Открыть файл");
        // FLAG_CHECK_LATER
        // В БУДУЩЕМ ПОЛУЧАТЬ СТАТУС РАЗДАЧИ ДЛЯ ПЕРВОНАЧАЛЬНОГО ЗНАЧЕНИЯ ОТ ЯДРА ---
        replaceStatusFileUploadButton.setGraphic(
                createIcon("/icons/start-sharing.svg")
        );
        // FLAG_CHECK_LATER ---------------------------------------------------------

        // Расположение всех элементов
        HBox selectedFileActions = new HBox(/*openFileButton, FLAG_CHECK_LATER*/replaceStatusFileUploadButton);

        selectedFileActions.visibleProperty().bind(
                files.getSelectionModel().selectedItemProperty().isNotNull()
        );

        selectedFileActions.managedProperty().bind(
                selectedFileActions.visibleProperty()
        );

        statusBar.getChildren().setAll(
                statusLabel,
                sizeFileLabel,
                statusFileLabel,
                countUploadsFileLabel,
                selectedFileActions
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

        replaceStatusFileUploadButton.disableProperty().bind(busy);

        deleteButton.setOnAction(event -> deleteSelectedFile());
        addFileButton.setOnAction(event -> chooseAndCopyFile());
        openFolderButton.setOnAction(event -> openSharedFolder());
        refreshButton.setOnAction(event -> refreshFiles());

        openFolderButton.setGraphic(createIcon("/icons/folder.svg"));
        addFileButton.setGraphic(createIcon("/icons/add.svg"));
        deleteButton.setGraphic(createIcon("/icons/delete.svg"));
        refreshButton.setGraphic(createIcon("/icons/refresh.svg"));
    }

    private void configureSharing() {
        replaceStatusFileUploadButton.setOnAction(event -> {
            SharedFileItem selected =
                    files.getSelectionModel().getSelectedItem();

            if (selected == null) {
                return;
            }

            ShareSnapshot share = sharesByName.get(selected.getName());

            if (share == null) {
                return;
            }

            boolean isSharing = share.state() == ShareState.SHARING;

            shareOperationRunning.set(true);

            ApiResponses.request(
                    () -> isSharing
                            ? shareApi.stopShare(share.shareId())
                            : shareApi.resumeShare(share.shareId()),
                    (updatedShare, error) -> {
                        shareOperationRunning.set(false);

                        if (error != null) {
                            shareStatus.setText(
                                    "Ошибка раздачи. " + ApiResponses.message(error)
                            );
                            return;
                        }

                        showShare(updatedShare);
                        shareStatus.setText("");
                    }
            );
        });
    }

    private void loadFiles(boolean showCount) {
        runFileTask("Не удалось прочитать папку раздач",
                sharedFilesService::listFileItems,
                items -> {
                    files.getItems().setAll(items);
                    files.getSelectionModel().clearSelection();

                    if (showCount) {
                        statusLabel.setText(
                                "Список файлов обновлён (" + items.size() + ")"
                        );

                        refreshShares();
                    }
                });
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
                statusBar,
                shareStatus
        );

        myFilesView.getStyleClass().add("my-files-view");
        fileActions.getStyleClass().add("file-actions");
        myFilesLabel.getStyleClass().add("screen-title");
        myFolderLabel.getStyleClass().add("folder-path");


        files.setMinHeight(0);
        //statusBar.setAlignment(Pos.CENTER_LEFT);
        //statusBar.setPadding(new Insets(10));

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
        int index = files.getSelectionModel().getSelectedIndex();

        if (index < 0) {
            return;
        }

        SharedFileItem selected = files.getItems().get(index);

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
            statusFileLabel.setText("");
            sizeFileLabel.setText("");
            countUploadsFileLabel.setText("");
            statusBar.getStyleClass().remove("card");
            return;
        }

        statusLabel.setText("Выбранный файл: " + selectedItem.getName());
        sizeFileLabel.setText("Размер: " + DataSizeFormatters.formatMiBValue(selectedItem.getSize()) + " МиБ");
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
    }

    private void updateShareDetails() {
        SharedFileItem selected =
                files.getSelectionModel().getSelectedItem();

        if (selected == null) {
            return;
        }

        ShareSnapshot share = sharesByName.get(selected.getName());

        boolean canControl = share != null
                && (share.state() == ShareState.SHARING
                || share.state() == ShareState.STOPPED);

        replaceStatusFileUploadButton.setVisible(canControl);
        replaceStatusFileUploadButton.setManaged(canControl);

        if (share == null) {
            statusFileLabel.setText("Состояние раздачи неизвестно");
            countUploadsFileLabel.setText("");
            return;
        }

        String stateText = switch (share.state()) {
            case PREPARING -> "Подготовка";
            case SHARING -> "Раздаётся";
            case STOPPED -> "Остановлена";
            case FAILED -> "Ошибка";
        };

        statusFileLabel.setText("Состояние: " + stateText);

        countUploadsFileLabel.setText(
                "Активных передач: " + share.activeUploadCount()
        );

        boolean isSharing = share.state() == ShareState.SHARING;

        replaceStatusFileUploadButton.setText(
                isSharing ? "Остановить раздачу" : "Начать раздачу"
        );

        replaceStatusFileUploadButton.setGraphic(
                createIcon(isSharing
                        ? "/icons/stop-sharing.svg"
                        : "/icons/start-sharing.svg")
        );
    }
}
