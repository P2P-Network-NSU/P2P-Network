package ru.nsu.p2p.tracker.repository;

import java.util.List;
import java.util.Optional;
import ru.nsu.p2p.common.model.CatalogQuery;
import ru.nsu.p2p.common.model.FileManifest;

public interface CatalogRepository {

    /**
     * Сохраняет новый файл в каталог. Если файл с таким fileId уже существует, метод обновляет
     * метаданные.
     */
    void save(FileManifest manifest, String title, String description);

    /**
     * Возвращает полный манифест файла по его ID. Используем Optional, так как файла может не быть
     * в базе.
     */
    Optional<FileManifest> getManifest(String fileId);

    /**
     * Выполняет поиск файлов по названию, описанию или исходному
     * имени файла с поддержкой пагинации.
     *
     * @param query параметры поиска
     * @return результат поиска с учётом заданного смещения
     *         и ограничения количества записей
     */
    SearchResult search(CatalogQuery query);

    /**
     * Результат поиска файлов в каталоге.
     *
     * @param entries записи текущей страницы
     * @param totalCount общее количество совпадений
     *                   до применения offset и limit
     */
    record SearchResult(List<FileRecord> entries, long totalCount) {
    }

    /**
     * Внутренняя сущность репозитория. Объединяет манифест и пользовательские метаданные. (В
     * будущем эта запись будет соответствовать строке в SQL-таблице).
     */
    record FileRecord(
        FileManifest manifest,
        String title,
        String description
    ) {

    }

}
