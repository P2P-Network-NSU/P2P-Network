package ru.nsu.p2p.ui.settings;

import javafx.scene.Parent;
import javafx.scene.control.*;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;

import java.io.IOException;

/**
 * Экран пользовательских настроек приложения.
 */
public class SettingsView {

    private final Parent root;

    private final CatalogSettingsStore store;

    private final ChoiceBox<Integer> pageSize = new ChoiceBox<>();
    private final ChoiceBox<Integer> visiblePages = new ChoiceBox<>();

    private final Label status = new Label();

    private final AppearancePane appearance;

    private final DownloadSettingsStore downloadSettings;

    private final CheckBox autoResume = new CheckBox(
            "Автоматически продолжать загрузки при запуске"
    );

    public SettingsView(
            CatalogSettingsStore store,
            AppearancePane appearance,
            DownloadSettingsStore downloadSettings
    ) {
        this.store = store;
        this.appearance = appearance;
        this.downloadSettings = downloadSettings;

        Label downloadsTitle = new Label("Загрузки");
        downloadsTitle.getStyleClass().add("settings-section-title");

        autoResume.setSelected(downloadSettings.autoResume());
        autoResume.setOnAction(event -> status.setText(""));

        Label title = new Label("Настройки");
        title.getStyleClass().add("screen-title");

        Label catalogTitle = new Label("Каталог сети");
        catalogTitle.getStyleClass().add("settings-section-title");

        pageSize.getItems().setAll(CatalogSettings.PAGE_SIZES);
        visiblePages.getItems().setAll(CatalogSettings.PAGE_COUNTS);

        fillSettings(store.current());

        GridPane grid = new GridPane();
        grid.setHgap(32);
        grid.setVgap(16);

        grid.addRow(0, new Label("Файлов на странице"), pageSize);
        grid.addRow(1, new Label("Видимых номеров страниц"), visiblePages);

        Button saveButton = new Button("Сохранить");
        Button resetButton = new Button("Сбросить");

        saveButton.setOnAction(event -> saveSettings());

        resetButton.setOnAction(event -> {
            fillSettings(CatalogSettings.DEFAULTS);
            autoResume.setSelected(false);
            appearance.reset();
            saveSettings();
        });

        pageSize.setOnAction(event -> status.setText(""));
        visiblePages.setOnAction(event -> status.setText(""));

        HBox buttons = new HBox(saveButton, resetButton);
        buttons.getStyleClass().add("file-actions");

        VBox view = new VBox(
                title,

                appearance,

                new Separator(),

                catalogTitle,
                grid,

                new Separator(),

                downloadsTitle,
                autoResume,

                new Separator(),

                buttons,
                status
        );

        view.getStyleClass().add("settings-view");

        ScrollPane scroll = new ScrollPane(view);
        scroll.setFitToWidth(true);
        scroll.getStyleClass().add("settings-scroll");

        this.root = scroll;
    }

    public Parent getView() {
        return root;
    }

    private void fillSettings(CatalogSettings settings) {
        pageSize.setValue(settings.pageSize());
        visiblePages.setValue(settings.visiblePages());
    }

    private void saveSettings() {
        try {
            CatalogSettings settings = new CatalogSettings(
                    pageSize.getValue(),
                    visiblePages.getValue()
            );

            store.save(settings);
            appearance.save();
            downloadSettings.save(autoResume.isSelected());

            status.setText("Настройки сохранены");
        } catch (IOException | IllegalArgumentException e) {
            status.setText("Не удалось сохранить настройки");
        }
    }
}