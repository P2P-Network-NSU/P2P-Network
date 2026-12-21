package ru.nsu.p2p.ui.files;

import java.io.File;
import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.nio.file.StandardCopyOption;
import ru.nsu.p2p.ui.storage.DirectoryService;

/**
 * Сервис работы с локальной папкой раздач.
 * Предоставляет операции чтения, копирования и удаления файлов,
 * а также формирования элементов таблицы локальных файлов.
 */
public final class SharedFilesService extends DirectoryService {

    private final Path tempDirectory;

    /**
     * Создаёт сервис для работы с локальными файлами.
     *
     * @param sharedDirectory директория раздаваемых файлов
     * @param tempDirectory директория временных файлов
     */
    public SharedFilesService(Path sharedDirectory, Path tempDirectory) {
        super(sharedDirectory);
        this.tempDirectory = tempDirectory;
    }

    /**
     * Получает список файлов непосредственно из папки раздач.
     * Поддиректории в результат не включаются.
     *
     * @return массив найденных файлов
     * @throws IOException если содержимое директории недоступно
     */
    File[] readSharedFiles() throws IOException {
        File[] foundFiles = getDirectory().toFile().listFiles(File::isFile);

        if (foundFiles == null) {
            throw new IOException(
                    "Не удалось прочитать папку: " + getDirectory()
            );
        }

        return foundFiles;
    }

    /**
     * Формирует элемент таблицы на основе локального файла.
     *
     * @param file локальный файл
     * @return элемент таблицы с размером и состоянием файла
     * @throws IOException если не удалось определить размер файла
     */
    SharedFileItem readFileItem(File file) throws IOException {
        long size = Files.size(file.toPath());
        return new SharedFileItem(file, size);
    }

    /**
     * Копирует файл в папку раздач с сохранением исходного имени.
     * Существующие файлы не перезаписываются.
     *
     * @param source путь к исходному файлу
     * @return элемент таблицы для созданной копии
     * @throws FileAlreadyExistsException если файл с таким именем уже существует
     * @throws IOException если произошла ошибка копирования
     *                     или чтения сведений о созданном файле
     */
    SharedFileItem copyFile(Path source) throws IOException {
        Path destination = getDirectory().resolve(source.getFileName());

        if (Files.exists(destination, LinkOption.NOFOLLOW_LINKS)) {
            throw new FileAlreadyExistsException(destination.toString());
        }

        Path staged = Files.createTempFile(tempDirectory, "share-", ".tmp");

        try {
            Files.copy(source, staged, StandardCopyOption.REPLACE_EXISTING);
            Files.move(staged, destination);

            return readFileItem(destination.toFile());
        } finally {
            Files.deleteIfExists(staged);
        }
    }

    /**
     * Удаляет файл из папки раздач.
     *
     * @param fileName имя удаляемого файла
     * @throws IOException если файл не удалось удалить
     */
    void deleteFile(String fileName) throws IOException {
        Files.delete(getDirectory().resolve(fileName));
    }

    /**
     * Формирует список элементов таблицы для файлов,
     * находящихся в папке раздач.
     *
     * @return список локальных файлов со сведениями об их размере и состоянии
     * @throws IOException если не удалось прочитать директорию
     *                     или получить сведения о файлах
     */
    List<SharedFileItem> listFileItems() throws IOException {
        List<SharedFileItem> items = new ArrayList<>();
        for (File file : readSharedFiles()) {
            items.add(readFileItem(file));
        }
        return items;
    }
}