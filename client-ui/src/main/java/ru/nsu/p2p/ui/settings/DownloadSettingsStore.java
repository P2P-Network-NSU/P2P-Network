package ru.nsu.p2p.ui.settings;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/**
 * Загружает и сохраняет настройки скачивания
 * для текущего профиля пользователя.
 */
public final class DownloadSettingsStore {

    private final Path file;
    private boolean autoResume;

    public DownloadSettingsStore(Path directory) {
        file = directory.resolve("downloads.properties");

        try (var reader = Files.newBufferedReader(file)) {
            Properties properties = new Properties();
            properties.load(reader);

            autoResume = Boolean.parseBoolean(
                    properties.getProperty("autoResume")
            );
        } catch (IOException | IllegalArgumentException e) {
            autoResume = false;
        }
    }

    public boolean autoResume() {
        return autoResume;
    }

    public void save(boolean enabled) throws IOException {
        Files.writeString(file, "autoResume=" + enabled + "\n");
        autoResume = enabled;
    }
}