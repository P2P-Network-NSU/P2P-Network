package ru.nsu.p2p.ui.settings;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Properties;

/**
 * Загружает и сохраняет настройки каталога
 * в директории текущего профиля.
 */
public final class CatalogSettingsStore {

    private final Path file;
    private CatalogSettings current;

    public CatalogSettingsStore(Path directory) {
        file = directory.resolve("catalog.properties");
        current = load();
    }

    public CatalogSettings current() {
        return current;
    }

    private CatalogSettings load() {
        Properties properties = new Properties();

        try (var reader = Files.newBufferedReader(file)) {
            properties.load(reader);

            return new CatalogSettings(
                    Integer.parseInt(properties.getProperty("pageSize")),
                    Integer.parseInt(properties.getProperty("visiblePages"))
            );
        } catch (IOException | IllegalArgumentException e) {
            return CatalogSettings.DEFAULTS;
        }
    }

    public void save(CatalogSettings value) throws IOException {
        Path temp = Files.createTempFile(
                file.getParent(), "catalog-", ".tmp"
        );

        try {
            Files.writeString(
                    temp,
                    "pageSize=" + value.pageSize()
                            + "\nvisiblePages=" + value.visiblePages() + "\n"
            );

            Files.move(
                    temp,
                    file,
                    StandardCopyOption.REPLACE_EXISTING
            );

            current = value;
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}