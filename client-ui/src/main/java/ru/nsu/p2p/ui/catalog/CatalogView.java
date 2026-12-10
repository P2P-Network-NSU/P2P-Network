package ru.nsu.p2p.ui.catalog;

import javafx.beans.binding.Bindings;
import javafx.beans.property.ReadOnlyLongWrapper;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.geometry.Insets;
import javafx.scene.Parent;
import javafx.scene.control.*;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import ru.nsu.p2p.common.api.CatalogApi;
import ru.nsu.p2p.common.model.CatalogEntry;
import ru.nsu.p2p.common.model.CatalogQuery;
import ru.nsu.p2p.ui.api.ApiResponses;
import ru.nsu.p2p.ui.format.DataSizeFormatters;

import static ru.nsu.p2p.ui.icons.SvgIconLoader.createIcon;

public class CatalogView {

    private final Parent root;

    private static final int LIMIT_PAGE = 1;

    private static final int ID_COLUMN_WIDTH = 100;
    private static final int NAME_COLUMN_WIDTH = 100;
    private static final int FORMAT_COLUMN_WIDTH = 100;
    private static final int SIZE_COLUMN_WIDTH = 30;
    private static final int PEERS_COLUMN_WIDTH = 30;

    private final CatalogApi catalogApi;

    private final TextField inputField;
    private final TableView<CatalogEntry> catalogTable;

    private final Button searchButton;

    private final Label status;
    private final HBox pagination = new HBox(6);
    private String activeQuery = "";
    private long currentPage = 1;
    private long totalPages;

    public CatalogView(CatalogApi catalogApi) {
        this.catalogApi = catalogApi;

        Label title = new Label("Каталог сети");
        title.getStyleClass().add("screen-title");

        inputField = new TextField();
        inputField.setPromptText("Имя файла");

        searchButton = new Button("Найти");
        searchButton.setGraphic(createIcon("/icons/search.svg"));

        status = new Label("Нажмите «Найти», чтобы открыть каталог");
        catalogTable = new TableView<>();
        VBox.setVgrow(catalogTable, Priority.ALWAYS);

        searchButton.setOnAction(event -> loadCatalog(inputField.getText().strip(), 1));

        pagination.setVisible(false);
        pagination.managedProperty().bind(pagination.visibleProperty());
        pagination.disableProperty().bind(searchButton.disableProperty());
        pagination.getStyleClass().add("pagination");

        inputField.setOnAction(event -> searchButton.fire());
        configureTable();

        HBox search = new HBox(inputField, searchButton);
        search.getStyleClass().add("search-box");
        HBox.setHgrow(inputField, Priority.ALWAYS);

        Label fileTitle = new Label("Выберите файл в таблице");
        fileTitle.getStyleClass().add("status-label");
        fileTitle.visibleProperty().bind(Bindings.isNotEmpty(catalogTable.getItems()));
        fileTitle.managedProperty().bind(fileTitle.visibleProperty());

        Label fileDescription = new Label();
        fileDescription.setWrapText(true);
        fileDescription.managedProperty().bind(fileDescription.textProperty().isNotEmpty());

        catalogTable.getSelectionModel().selectedItemProperty().addListener((obs, oldFile, file) -> {
            if (file == null) {
                fileTitle.setText("Выберите файл в таблице");
                fileDescription.setText("");
                return;
            }

            String titleText = file.title();
            fileTitle.setText(titleText == null || titleText.isBlank() ? file.originalName() : titleText);

            String description = file.description();
            fileDescription.setText(description == null || description.isBlank()
                    ? "Описание не указано"
                    : description);
        });

        VBox details = new VBox(status, fileTitle, fileDescription);
        details.getStyleClass().add("status-bar");

        VBox view = new VBox(title, search, catalogTable, pagination, new Separator(), details);
        view.setPadding(new Insets(24));
        view.getStyleClass().add("catalog-view");

        this.root = view;
    }

    public Parent getView() {
        return root;
    }

    public void onOpen() {
        searchButton.fire();
    }

    private void loadCatalog(String queryText, long pageNumber) {
        long offset = (pageNumber - 1) * LIMIT_PAGE;
        searchButton.setDisable(true);
        status.setText("Загрузка каталога…");

        ApiResponses.request(
                () -> catalogApi.search(new CatalogQuery(queryText, offset, LIMIT_PAGE)),
                (page, error) -> {
                    searchButton.setDisable(false);

                    if (error != null) {
                        status.setText("Ошибка каталога. " + ApiResponses.message(error));
                        return;
                    }

                    long pageCount = Math.ceilDiv(page.totalCount(), LIMIT_PAGE);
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
                            ? (queryText.isEmpty() ? "Каталог пуст" : "Ничего не найдено")
                            : "Файлов: " + page.totalCount());

                    updatePagination();
                }
        );
    }

    private void configureTable() {
        // Таблица
        catalogTable.getStyleClass().addAll("files-table");
        catalogTable.setColumnResizePolicy(
                TableView.CONSTRAINED_RESIZE_POLICY_ALL_COLUMNS
        );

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
    }

    private void updatePagination() {
        pagination.getChildren().clear();
        pagination.setVisible(totalPages > 1);
        if (totalPages <= 1) {
            return;
        }

        long first = Math.max(1, Math.min(currentPage - 1, totalPages - 2));
        long last = Math.min(totalPages, first + 2);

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
}