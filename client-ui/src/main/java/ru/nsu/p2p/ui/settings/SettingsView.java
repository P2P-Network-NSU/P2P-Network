package ru.nsu.p2p.ui.settings;

import javafx.scene.Parent;
import javafx.scene.control.Label;
import javafx.scene.layout.VBox;

/**
 * Экран настроек клиентского приложения.
 * Содержит временную заглушку раздела.
 */
public class SettingsView {

    private final Parent root;

    public SettingsView() {
        Label title = new Label("Настройки");
        title.getStyleClass().add("screen-title");

        Label placeholder = new Label("Раздел находится в разработке");

        VBox view = new VBox(title, placeholder);
        view.getStyleClass().add("settings-view");

        this.root = view;
    }

    public Parent getView() {
        return root;
    }
}