package ru.nsu.p2p.ui.catalog;

import javafx.geometry.Insets;
import javafx.scene.Parent;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import ru.nsu.p2p.common.api.CatalogApi;
import ru.nsu.p2p.common.model.CatalogQuery;
import ru.nsu.p2p.ui.api.ApiResponses;

public class CatalogView {

    private final Parent root;

    public CatalogView(CatalogApi catalogApi) {
        Label title = new Label("Каталог сети");
        title.getStyleClass().add("screen-title");

        Button refreshButton = new Button("Обновить каталог");
        Label status = new Label("Нажмите «Обновить каталог»");
        ListView<String> files = new ListView<>();
        VBox.setVgrow(files, Priority.ALWAYS);

        refreshButton.setOnAction(event -> {
            refreshButton.setDisable(true);
            status.setText("Загрузка каталога…");

            ApiResponses.request(() -> catalogApi.search(new CatalogQuery("", 0, 20)), (page, error) -> {
                refreshButton.setDisable(false);
                if (error != null) {
                    status.setText("Ошибка каталога. " + ApiResponses.message(error));
                    return;
                }
                files.getItems().setAll(page.entries().stream()
                    .map(file -> file.title() + " · " + file.originalName()
                        + " · пиров " + file.availablePeerCount())
                    .toList());
                status.setText(page.entries().isEmpty() ? "Каталог пуст" : "Файлов: " + page.entries().size());
            });
        });

        VBox view = new VBox(12, title, refreshButton, status, files);
        view.setPadding(new Insets(24));
        view.getStyleClass().add("catalog-view");

        this.root = view;
    }

    public Parent getView() {
        return root;
    }
}