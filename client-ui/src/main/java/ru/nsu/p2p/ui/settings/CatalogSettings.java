package ru.nsu.p2p.ui.settings;

import java.util.List;

/**
 * Пользовательские настройки сетевого каталога.
 */
public record CatalogSettings(int pageSize, int visiblePages) {

    public static final List<Integer> PAGE_SIZES =
            List.of(10, 20, 30, 50, 100);

    public static final List<Integer> PAGE_COUNTS =
            List.of(3, 5, 7);

    public static final CatalogSettings DEFAULTS =
            new CatalogSettings(20, 5);

    public CatalogSettings {
        if (!PAGE_SIZES.contains(pageSize)
                || !PAGE_COUNTS.contains(visiblePages)) {
            throw new IllegalArgumentException(
                    "Некорректные настройки каталога"
            );
        }
    }
}