package ru.nsu.p2p.ui.catalog;

import javafx.beans.binding.Bindings;
import javafx.beans.property.ReadOnlyLongWrapper;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.scene.Parent;
import javafx.scene.control.*;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import ru.nsu.p2p.common.api.CatalogApi;
import ru.nsu.p2p.common.model.CatalogEntry;
import ru.nsu.p2p.common.model.CatalogQuery;
import ru.nsu.p2p.common.model.PeerInfo;
import ru.nsu.p2p.ui.api.ApiResponses;
import ru.nsu.p2p.ui.format.DataSizeFormatters;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.SimpleBooleanProperty;
import ru.nsu.p2p.common.transfer.TransferSnapshot;
import ru.nsu.p2p.ui.settings.CatalogSettings;
import java.util.function.Supplier;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;
import java.util.function.Function;

import static ru.nsu.p2p.ui.icons.SvgIconLoader.createIcon;

/**
 * Экран сетевого каталога файлов.
 * Обеспечивает поиск, постраничную навигацию и получение
 * сведений о выбранном файле и доступных источниках.
 */
public class CatalogView {

    private final Parent root;

    private final Supplier<CatalogSettings> settings;

    private long catalogVersion;

    // Основная таблица каталога
    private static final int ID_COLUMN_WIDTH = 100;
    private static final int NAME_COLUMN_WIDTH = 100;
    private static final int FORMAT_COLUMN_WIDTH = 100;
    private static final int SIZE_COLUMN_WIDTH = 30;
    private static final int PEERS_COLUMN_WIDTH = 30;

    // Таблица источников
    private static final int PEERS_TABLE_WIDTH = 300;
    private static final int PEERS_TABLE_MIN_WIDTH = 240;
    private static final int PEERS_TABLE_HEIGHT = 160;
    private static final int HOST_COLUMN_WIDTH = 210;
    private static final int PORT_COLUMN_WIDTH = 90;

    private final CatalogApi catalogApi;

    private final TextField inputField;
    private final TableView<CatalogEntry> catalogTable;

    private final Button searchButton;
    private final Button downloadButton = new Button();

    private final BooleanProperty startingDownload =
            new SimpleBooleanProperty(false);

    private final Label status;
    private final HBox pagination = new HBox();
    private String activeQuery = "";
    private long currentPage = 1;
    private long totalPages;

    private final Label fileTitle = new Label("Выберите файл в таблице");
    private final Label fileDescription = new Label();
    private final Label fileInfo = new Label();
    private final Label peersStatus = new Label();

    private final TableView<PeerInfo> peersTable = new TableView<>();

    private long selectionVersion;

    /**
     * Создаёт экран каталога с указанным API.
     *
     * @param catalogApi интерфейс взаимодействия с каталогом
     */
    public CatalogView(
            CatalogApi catalogApi,
            Supplier<CatalogSettings> settings
    ) {
        this.catalogApi = catalogApi;
        this.settings = settings;

        Label title = new Label("Каталог сети");
        title.getStyleClass().add("screen-title");

        inputField = new TextField();
        searchButton = new Button("Найти");
        status = new Label();
        catalogTable = new TableView<>();

        configureTable();
        configurePagination();

        VBox view = new VBox(
                title,
                createSearchBox(),
                catalogTable,
                pagination,
                new Separator(),
                createFileDetails()
        );

        view.getStyleClass().add("catalog-view");

        this.root = view;
    }

    /**
     * Возвращает корневой элемент экрана каталога.
     *
     * @return корневой элемент интерфейса
     */
    public Parent getView() {
        return root;
    }

    /**
     * Обновляет содержимое каталога при открытии раздела.
     */
    public void onOpen() {
        loadCatalog(inputField.getText().strip(), 1);
    }

    /**
     * Возвращает идентификатор выбранного файла.
     *
     * @return идентификатор файла или null,
     *         если ни одна запись не выбрана
     */
    public String getSelectedFileId() {
        CatalogEntry file = catalogTable.getSelectionModel().getSelectedItem();
        return file == null ? null : file.fileId();
    }

    /**
     * Настраивает запуск скачивания выбранного файла.
     *
     * @param start операция запуска скачивания
     * @param onStarted обработчик успешного запуска
     */
    public void configureDownload(
            Function<String, CompletionStage<TransferSnapshot>> start,
            Consumer<TransferSnapshot> onStarted
    ) {
        downloadButton.setOnAction(event -> {
            String fileId = getSelectedFileId();

            if (fileId == null || startingDownload.get()) {
                return;
            }

            startingDownload.set(true);

            ApiResponses.request(
                    () -> start.apply(fileId),
                    (transfer, error) -> {
                        startingDownload.set(false);

                        if (error != null) {
                            status.setText(
                                    "Не удалось начать загрузку. "
                                            + ApiResponses.message(error)
                            );
                            return;
                        }

                        onStarted.accept(transfer);
                    }
            );
        });
    }

    private HBox createSearchBox() {
        inputField.setPromptText("Имя файла");

        searchButton.setGraphic(createIcon("/icons/search.svg"));
        searchButton.setOnAction(event ->
                loadCatalog(inputField.getText().strip(), 1)
        );

        inputField.setOnAction(event -> searchButton.fire());

        downloadButton.setGraphic(createIcon("/icons/download.svg"));

        downloadButton.disableProperty().bind(
                catalogTable.getSelectionModel().selectedItemProperty().isNull()
                        .or(searchButton.disableProperty())
                        .or(startingDownload)
        );

        downloadButton.textProperty().bind(
                Bindings.when(startingDownload)
                        .then("Запуск…")
                        .otherwise("Скачать")
        );

        HBox search = new HBox(inputField, searchButton, downloadButton);
        search.getStyleClass().add("search-box");
        HBox.setHgrow(inputField, Priority.ALWAYS);

        return search;
    }

    private void configureTable() {
        // Таблица
        catalogTable.getStyleClass().addAll("files-table");
        catalogTable.setColumnResizePolicy(
                TableView.CONSTRAINED_RESIZE_POLICY_ALL_COLUMNS
        );

        catalogTable.getSelectionModel()
                .selectedItemProperty()
                .addListener((obs, oldFile, file) -> showFileDetails(file));

        TableColumn<CatalogEntry, String> fileIdColumn = new TableColumn<>("Идентификатор");
        TableColumn<CatalogEntry, String> nameColumn = new TableColumn<>("Название");
        TableColumn<CatalogEntry, String> formatColumn = new TableColumn<>("Тип");
        TableColumn<CatalogEntry, Number> sizeColumn = new TableColumn<>("Размер, МиБ");
        TableColumn<CatalogEntry, Number> peersColumn = new TableColumn<>("Источники");

        // Фабрики значений
        fileIdColumn.setCellValueFactory(cellData ->
                new ReadOnlyStringWrapper(cellData.getValue().fileId())
        );

        nameColumn.setCellValueFactory(cellData ->
                new ReadOnlyStringWrapper(cellData.getValue().title())
        );

        formatColumn.setCellValueFactory(cellData ->
                new ReadOnlyStringWrapper(cellData.getValue().mediaType())
        );

        sizeColumn.setCellValueFactory(cellData ->
                new ReadOnlyLongWrapper(cellData.getValue().sizeBytes())
        );

        peersColumn.setCellValueFactory(cellData ->
                new ReadOnlyObjectWrapper<>(cellData.getValue().availablePeerCount())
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

        peersColumn.setStyle("-fx-alignment: center-right;");

        fileIdColumn.setPrefWidth(ID_COLUMN_WIDTH);
        nameColumn.setPrefWidth(NAME_COLUMN_WIDTH);
        formatColumn.setPrefWidth(FORMAT_COLUMN_WIDTH);
        sizeColumn.setPrefWidth(SIZE_COLUMN_WIDTH);
        peersColumn.setPrefWidth(PEERS_COLUMN_WIDTH);

        catalogTable.getColumns().add(fileIdColumn);
        catalogTable.getColumns().add(nameColumn);
        catalogTable.getColumns().add(formatColumn);
        catalogTable.getColumns().add(sizeColumn);
        catalogTable.getColumns().add(peersColumn);

        VBox.setVgrow(catalogTable, Priority.ALWAYS);
        configureContextMenu();
        configureTooltipColumn(fileIdColumn);
        configureTooltipColumn(nameColumn);
        configureTooltipColumn(formatColumn);
    }

    private void configurePagination() {
        pagination.setVisible(false);
        pagination.managedProperty().bind(pagination.visibleProperty());
        pagination.disableProperty().bind(searchButton.disableProperty());
        pagination.getStyleClass().add("pagination");
    }

    private void configurePeersTable() {
        peersTable.getStyleClass().add("files-table");
        peersTable.setColumnResizePolicy(
                TableView.CONSTRAINED_RESIZE_POLICY_ALL_COLUMNS
        );

        peersTable.setPrefWidth(PEERS_TABLE_WIDTH);
        peersTable.setMinWidth(PEERS_TABLE_MIN_WIDTH);
        peersTable.setPrefHeight(PEERS_TABLE_HEIGHT);
        peersTable.setMaxHeight(PEERS_TABLE_HEIGHT);

        peersTable.setPlaceholder(peersStatus);

        peersTable.visibleProperty().bind(
                catalogTable.getSelectionModel()
                        .selectedItemProperty().isNotNull()
        );
        peersTable.managedProperty().bind(peersTable.visibleProperty());

        TableColumn<PeerInfo, String> hostColumn =
                new TableColumn<>("Источник");

        TableColumn<PeerInfo, Number> portColumn =
                new TableColumn<>("Порт");

        hostColumn.setCellValueFactory(cellData ->
                new ReadOnlyStringWrapper(
                        cellData.getValue().address().host()
                )
        );

        portColumn.setCellValueFactory(cellData ->
                new ReadOnlyObjectWrapper<>(
                        cellData.getValue().address().port()
                )
        );

        hostColumn.setPrefWidth(HOST_COLUMN_WIDTH);
        portColumn.setPrefWidth(PORT_COLUMN_WIDTH);

        portColumn.setStyle("-fx-alignment: center-right;");

        peersTable.getColumns().add(hostColumn);
        peersTable.getColumns().add(portColumn);
    }

    private VBox createFileDetails() {
        configurePeersTable();

        fileTitle.getStyleClass().add("status-label");

        fileDescription.setWrapText(true);
        fileDescription.managedProperty().bind(
                fileDescription.textProperty().isNotEmpty()
        );

        fileInfo.managedProperty().bind(
                fileInfo.textProperty().isNotEmpty()
        );

        VBox fileDetails = new VBox(fileTitle, fileDescription, fileInfo);
        fileDetails.getStyleClass().add("catalog-file-details");
        fileDetails.setMinWidth(0);
        HBox.setHgrow(fileDetails, Priority.ALWAYS);

        HBox card = new HBox(fileDetails, peersTable);
        card.getStyleClass().add("catalog-file-card");
        card.visibleProperty().bind(
                Bindings.isNotEmpty(catalogTable.getItems())
        );
        card.managedProperty().bind(card.visibleProperty());

        VBox details = new VBox(status, card);
        details.getStyleClass().add("status-bar");

        return details;
    }


    private void loadCatalog(String queryText, long pageNumber) {
        long version = ++catalogVersion;

        CatalogSettings current = settings.get();

        int pageSize = current.pageSize();
        long offset = (pageNumber - 1) * pageSize;

        searchButton.setDisable(true);
        status.setText("Загрузка каталога…");

        ApiResponses.request(
                () -> catalogApi.search(
                        new CatalogQuery(queryText, offset, pageSize)
                ),
                (page, error) -> {
                    if (version != catalogVersion) {
                        return;
                    }

                    searchButton.setDisable(false);

                    if (error != null) {
                        status.setText(
                                "Ошибка каталога. " + ApiResponses.message(error)
                        );
                        return;
                    }

                    long pageCount = Math.ceilDiv(
                            page.totalCount(), pageSize
                    );

                    if (pageCount > 0 && pageNumber > pageCount) {
                        loadCatalog(queryText, pageCount);
                        return;
                    }

                    activeQuery = queryText;
                    currentPage = pageCount == 0 ? 1 : pageNumber;
                    totalPages = pageCount;

                    catalogTable.getItems().setAll(page.entries());
                    catalogTable.getSelectionModel().clearSelection();

                    status.setText(page.totalCount() == 0
                            ? (queryText.isEmpty()
                            ? "Каталог пуст"
                            : "Ничего не найдено")
                            : "Файлов по запросу: " + page.totalCount());

                    updatePagination(current.visiblePages());
                }
        );
    }

    private void updatePagination(int visiblePages) {
        pagination.getChildren().clear();
        pagination.setVisible(totalPages > 1);
        if (totalPages <= 1) {
            return;
        }

        long first = Math.max(1, Math.min(
                currentPage - visiblePages / 2,
                totalPages - visiblePages + 1
        ));

        long last = Math.min(
                totalPages,
                first + visiblePages - 1
        );

        if (first > 1) {
            addPageButton("...", 1);
        }
        if (currentPage > 1) {
            addPageButton("‹", currentPage - 1);
        }

        for (long number = first; number <= last; number++) {
            addPageButton(Long.toString(number), number);
        }

        if (currentPage < totalPages) {
            addPageButton("›", currentPage + 1);
        }
        if (last < totalPages) {
            addPageButton("...", totalPages);
        }
    }

    private void addPageButton(String text, long pageNumber) {
        Button button = new Button(text);
        button.setDisable(pageNumber == currentPage);
        button.setOnAction(event -> loadCatalog(activeQuery, pageNumber));
        pagination.getChildren().add(button);
    }


    private void showFileDetails(CatalogEntry file) {
        long version = ++selectionVersion;

        peersTable.getItems().clear();
        fileInfo.setText("");
        fileDescription.setText("");

        if (file == null) {
            fileTitle.setText("Выберите файл в таблице");
            return;
        }

        String title = file.title();
        fileTitle.setText(title == null || title.isBlank()
                ? file.originalName()
                : title);

        String description = file.description();
        fileDescription.setText(description == null || description.isBlank()
                ? "Описание не указано"
                : description);

        loadManifest(file.fileId(), version);
        loadPeers(file.fileId(), version);
    }

    private void loadManifest(String fileId, long version) {
        fileInfo.setText("Загрузка сведений о файле…");

        ApiResponses.request(
                () -> catalogApi.getManifest(fileId),
                (manifest, error) -> {
                    if (version != selectionVersion) {
                        return;
                    }

                    if (error != null) {
                        fileInfo.setText(
                                "Ошибка получения сведений. "
                                        + ApiResponses.message(error)
                        );
                        return;
                    }

                    fileInfo.setText(
                            "Имя файла: " + manifest.originalName()
                                    + "\nРазмер: "
                                    + DataSizeFormatters.formatMiBValue(manifest.sizeBytes())
                                    + " МиБ"
                                    + "\nКоличество чанков: " + manifest.chunkHashes().size()
                    );
                }
        );
    }

    private void loadPeers(String fileId, long version) {
        peersStatus.setText("Загрузка источников…");

        ApiResponses.request(
                () -> catalogApi.getPeers(fileId),
                (peerList, error) -> {
                    if (version != selectionVersion) {
                        return;
                    }

                    if (error != null) {
                        peersStatus.setText("Ошибка загрузки источников");
                        return;
                    }

                    peersTable.getItems().setAll(peerList.peers());
                    peersStatus.setText("Нет доступных источников");
                }
        );
    }


    private void copyToClipboard(String text) {
        ClipboardContent content = new ClipboardContent();
        content.putString(text);

        Clipboard.getSystemClipboard().setContent(content);
    }

    private void configureContextMenu() {
        catalogTable.setRowFactory(table -> {
            TableRow<CatalogEntry> row = new TableRow<>();

            MenuItem copyId = new MenuItem("Скопировать идентификатор");
            MenuItem copyName = new MenuItem("Скопировать имя файла");

            copyId.setOnAction(event -> {
                CatalogEntry file = row.getItem();

                if (file != null) {
                    copyToClipboard(file.fileId());
                }
            });

            copyName.setOnAction(event -> {
                CatalogEntry file = row.getItem();

                if (file != null) {
                    copyToClipboard(file.originalName());
                }
            });

            MenuItem download = new MenuItem("Скачать");
            download.setGraphic(createIcon("/icons/download.svg"));

            download.disableProperty().bind(
                    startingDownload.or(searchButton.disableProperty())
            );

            download.setOnAction(event -> {
                if (!row.isEmpty()) {
                    catalogTable.getSelectionModel().clearAndSelect(row.getIndex());
                    downloadButton.fire();
                }
            });

            ContextMenu menu = new ContextMenu(
                    download,
                    new SeparatorMenuItem(),
                    copyId,
                    copyName
            );

            row.contextMenuProperty().bind(
                    Bindings.when(row.emptyProperty())
                            .then((ContextMenu) null)
                            .otherwise(menu)
            );

            return row;
        });
    }

    private void configureTooltipColumn(
            TableColumn<CatalogEntry, String> column
    ) {
        column.setCellFactory(col -> new TableCell<>() {
            private final Tooltip tooltip = new Tooltip();

            @Override
            protected void updateItem(String value, boolean empty) {
                super.updateItem(value, empty);

                if (empty || value == null || value.isBlank()) {
                    setText(null);
                    setTooltip(null);
                    return;
                }

                setText(value);
                tooltip.setText(value);
                setTooltip(tooltip);
            }
        });
    }
}