package ru.nsu.p2p.common.model;

import java.util.List;

/**
 * Страница результатов поиска по каталогу трекера.
 * Пагинация основана на смещении относительно начала выдачи.
 *
 * @param entries список файлов на текущей странице
 * @param nextOffset смещение для запроса следующей страницы
 *                   или 0, если продолжения нет
 * @param totalCount общее количество файлов, соответствующих
 *                   поисковому запросу, без учёта пагинации
 */
public record CatalogPage(
        List<CatalogEntry> entries,
        long nextOffset,
        long totalCount
) {
    public CatalogPage {
        entries = List.copyOf(entries);
    }
}