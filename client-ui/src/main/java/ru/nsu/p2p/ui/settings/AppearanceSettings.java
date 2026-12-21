package ru.nsu.p2p.ui.settings;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Properties;

/**
 * Настройки внешнего вида приложения.
 */
public record AppearanceSettings(
        boolean dark,
        String accent,
        String image,
        int intensity,
        int tableTransparency
) {
    public static final AppearanceSettings DEFAULTS =
        new AppearanceSettings(false, "#5275D9", "", 12, 60);

    public AppearanceSettings {
        if (!accent.matches("#[0-9a-fA-F]{6}")
                || intensity < 0 || intensity > 25
                || tableTransparency < 0 || tableTransparency > 100) {
            throw new IllegalArgumentException(
                    "Некорректное оформление"
            );
        }
    }

    public static AppearanceSettings load(Path file) {
        Properties p = new Properties();

        try (var reader = Files.newBufferedReader(file)) {
            p.load(reader);

            return new AppearanceSettings(
                    Boolean.parseBoolean(p.getProperty("dark")),
                    p.getProperty("accent", DEFAULTS.accent()),
                    p.getProperty("image", ""),
                    Integer.parseInt(p.getProperty("intensity", "12")),
                    Integer.parseInt(p.getProperty("tableTransparency", "60"))
            );
        } catch (IOException | IllegalArgumentException e) {
            return DEFAULTS;
        }
    }

    public void save(Path file) throws IOException {
        Properties p = new Properties();

        p.setProperty("dark", Boolean.toString(dark));
        p.setProperty("accent", accent);
        p.setProperty("image", image);
        p.setProperty("intensity", Integer.toString(intensity));
        p.setProperty("tableTransparency",
                Integer.toString(tableTransparency));

        Path temp = Files.createTempFile(
                file.getParent(), "appearance-", ".tmp"
        );

        try {
            try (var writer = Files.newBufferedWriter(temp)) {
                p.store(writer, null);
            }

            Files.move(
                    temp,
                    file,
                    StandardCopyOption.REPLACE_EXISTING
            );
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}