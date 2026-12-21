package ru.nsu.p2p.ui.api;

import ru.nsu.p2p.common.api.*;

/**
 * Интерфейсы клиента, которые {@code Main} передаёт приложению JavaFX при запуске.
 * В обычном режиме их реализуют компоненты клиента, в деморежиме — {@code DemoClient}.
 *
 * @param catalog поиск файлов в сетевом каталоге
 * @param transfers управление загрузками из каталога и получение их состояния
 * @param shares управление раздачами файлов
 * @param lifecycle запуск, остановка и получение состояния клиента
 * @param events подписка на события клиента
 */
public record ClientApis(
        CatalogApi catalog,
        TransferApi transfers,
        ShareApi shares,
        ClientLifecycle lifecycle,
        ClientEvents events
) {
}