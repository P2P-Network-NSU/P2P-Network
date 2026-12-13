package ru.nsu.p2p.ui.storage;

import java.nio.file.Path;

/**
 * Базовый класс сервисов, работающих с локальными
 * директориями приложения.
 */
public class DirectoryService {
    private final Path path;

    /**
     * Создаёт сервис для указанной директории.
     *
     * @param directory путь к рабочей директории
     */
    public DirectoryService(Path directory) {
        this.path = directory;
    }

    /**
     * Возвращает рабочую директорию сервиса.
     *
     * @return путь к директории
     */
    public Path getDirectory() {
        return path;
    }
}
