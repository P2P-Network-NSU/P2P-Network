package ru.nsu.p2p.ui.files;

import java.io.File;

/**
 * Представляет строку таблицы локальных файлов.
 *
 * @param file локальный файл
 * @param size размер файла в байтах
 */
public record SharedFileItem(File file, long size) {

    /**
     * Возвращает имя файла без пути к родительской директории.
     *
     * @return имя файла
     */
    public String getName() {
        return file.getName();
    }

    /**
     * Возвращает сохранённый размер файла.
     *
     * @return размер файла в байтах
     */
    public long getSize() {
        return size;
    }
}