package ru.nsu.p2p.ui.settings;

import javafx.scene.control.*;
import javafx.scene.image.Image;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import javafx.stage.FileChooser;
import java.util.Locale;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Панель настройки внешнего вида приложения.
 */
public final class AppearancePane extends VBox {

    private final StackPane window;
    private final Region wallpaper;
    private final Path settingsFile;

    private final CheckBox darkTheme =
            new CheckBox("Тёмная тема");

    private final ColorPicker accentColor =
            new ColorPicker();

    private final Slider intensity =
            new Slider(0, 25, 12);
    private final Slider tableTransparency =
            new Slider(0, 100, 60);

    private final Label imageName = new Label();

    private String imagePath = "";
    private Image currentImage;

    public AppearancePane(
            StackPane window,
            Region wallpaper,
            Path settingsDirectory
    ) {
        super(16);

        this.window = window;
        this.wallpaper = wallpaper;
        this.settingsFile =
                settingsDirectory.resolve("appearance.properties");

        Label title = new Label("Внешний вид");
        title.getStyleClass().add("settings-section-title");

        accentColor.getCustomColors().setAll(
                Color.web("#5275D9"),
                Color.web("#8B5CF6"),
                Color.web("#10B981"),
                Color.web("#F59E0B"),
                Color.web("#EC4899"),
                Color.web("#06B6D4")
        );

        HBox colorRow = new HBox(
                new Label("Акцентный цвет"),
                accentColor
        );
        colorRow.getStyleClass().add("settings-row");

        Button chooseImage = new Button("Выбрать фон");
        Button clearImage = new Button("Убрать фон");

        chooseImage.setOnAction(event -> chooseBackground());
        clearImage.setOnAction(event -> setBackgroundImage(""));

        HBox backgroundButtons = new HBox(
                chooseImage,
                clearImage
        );
        backgroundButtons.getStyleClass().add("file-actions");

        imageName.getStyleClass().add("folder-path");

        intensity.setShowTickMarks(true);
        intensity.setShowTickLabels(true);
        intensity.setMajorTickUnit(5);
        intensity.setBlockIncrement(1);
        intensity.setPrefWidth(300);

        wallpaper.opacityProperty().bind(
                intensity.valueProperty().divide(100.0)
        );

        Label intensityValue = new Label();

        intensityValue.textProperty().bind(
                intensity.valueProperty().asString("%.0f%%")
        );

        HBox intensityRow = new HBox(
                new Label("Интенсивность фона"),
                intensity,
                intensityValue
        );

        intensityRow.getStyleClass().add("settings-row");

        tableTransparency.setShowTickMarks(true);
        tableTransparency.setShowTickLabels(true);
        tableTransparency.setMajorTickUnit(25);
        tableTransparency.setMinorTickCount(4);
        tableTransparency.setBlockIncrement(5);
        tableTransparency.setPrefWidth(300);

        Label transparencyValue = new Label();

        transparencyValue.textProperty().bind(
                tableTransparency.valueProperty().asString("%.0f%%")
        );

        HBox transparencyRow = new HBox(
                new Label("Прозрачность таблиц"),
                tableTransparency,
                transparencyValue
        );

        transparencyRow.getStyleClass().add("settings-row");

        tableTransparency.valueProperty().addListener(
                (observable, oldValue, newValue) -> applyColors()
        );

        darkTheme.setOnAction(event -> applyColors());
        accentColor.setOnAction(event -> applyColors());

        getChildren().addAll(
                title,
                darkTheme,
                colorRow,
                backgroundButtons,
                imageName,
                intensityRow,
                transparencyRow
        );

        fillSettings(AppearanceSettings.load(settingsFile));
    }

    private void fillSettings(AppearanceSettings settings) {
        darkTheme.setSelected(settings.dark());
        accentColor.setValue(Color.web(settings.accent()));
        intensity.setValue(settings.intensity());
        tableTransparency.setValue(settings.tableTransparency());

        applyColors();
        setBackgroundImage(settings.image());
    }

    private void applyColors() {
        boolean dark = darkTheme.isSelected();

        if (dark && !window.getStyleClass().contains("dark")) {
            window.getStyleClass().add("dark");
        } else if (!dark) {
            window.getStyleClass().remove("dark");
        }

        Color accent = accentColor.getValue();

        Color base = dark
                ? Color.web("#20242E")
                : Color.WHITE;

        Color hover = base.interpolate(accent, 0.13);
        Color selected = base.interpolate(accent, 0.28);

        double opacity = 1.0 - tableTransparency.getValue() / 100.0;

        String tableBackground = String.format(
                Locale.ROOT,
                "rgba(%d, %d, %d, %.2f)",
                Math.round(base.getRed() * 255),
                Math.round(base.getGreen() * 255),
                Math.round(base.getBlue() * 255),
                opacity
        );

        window.setStyle(
                "-app-accent: " + toHex(accent) + ";"
                        + "-app-hover: " + toHex(hover) + ";"
                        + "-app-selected: " + toHex(selected) + ";"
                        + "-app-table-background: " + tableBackground + ";"
        );
    }

    private String toHex(Color color) {
        return String.format(
                "#%02X%02X%02X",
                Math.round(color.getRed() * 255),
                Math.round(color.getGreen() * 255),
                Math.round(color.getBlue() * 255)
        );
    }

    private void chooseBackground() {
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Выберите фоновое изображение");

        chooser.getExtensionFilters().add(
                new FileChooser.ExtensionFilter(
                        "Изображения",
                        "*.png", "*.jpg", "*.jpeg"
                )
        );

        File file = chooser.showOpenDialog(
                getScene().getWindow()
        );

        if (file != null) {
            setBackgroundImage(file.getAbsolutePath());
        }
    }

    private void setBackgroundImage(String path) {
        imagePath = path;
        currentImage = null;

        wallpaper.setBackground(Background.EMPTY);

        if (path.isBlank()) {
            imageName.setText("Фоновое изображение не выбрано");
            return;
        }

        try {
            Path file = Path.of(path);

            if (!Files.isRegularFile(file)) {
                imageName.setText("Фоновое изображение недоступно");
                return;
            }

            Image image = new Image(
                    file.toUri().toString(),
                    1920, 1080,
                    true, true, true
            );

            currentImage = image;

            image.errorProperty().addListener(
                    (observable, oldValue, error) -> {
                        if (error && currentImage == image) {
                            wallpaper.setBackground(Background.EMPTY);
                            imageName.setText("Ошибка загрузки изображения");
                        }
                    }
            );

            if (image.isError()) {
                imageName.setText("Ошибка загрузки изображения");
                return;
            }

            BackgroundSize size = new BackgroundSize(
                    BackgroundSize.AUTO,
                    BackgroundSize.AUTO,
                    false, false,
                    false, true
            );

            BackgroundImage background = new BackgroundImage(
                    image,
                    BackgroundRepeat.NO_REPEAT,
                    BackgroundRepeat.NO_REPEAT,
                    BackgroundPosition.CENTER,
                    size
            );

            wallpaper.setBackground(new Background(background));

            imageName.setText(file.getFileName().toString());

        } catch (IllegalArgumentException e) {
            imageName.setText("Некорректное фоновое изображение");
        }
    }

    public void save() throws IOException {
        new AppearanceSettings(
                darkTheme.isSelected(),
                toHex(accentColor.getValue()),
                imagePath,
                (int) Math.round(intensity.getValue()),
                (int) Math.round(tableTransparency.getValue())
        ).save(settingsFile);
    }

    public void reset() {
        fillSettings(AppearanceSettings.DEFAULTS);
    }
}