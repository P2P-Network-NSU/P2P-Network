package ru.nsu.p2p.ui.api;

import ru.nsu.p2p.common.api.CatalogApi;
import ru.nsu.p2p.common.api.ClientEvents;
import ru.nsu.p2p.common.api.ClientLifecycle;
import ru.nsu.p2p.common.api.PeerDownloadApi;
import ru.nsu.p2p.common.api.ShareApi;
import ru.nsu.p2p.common.api.TransferApi;

/**
 * Интерфейсы клиента, которые {@code Main} передаёт приложению JavaFX при запуске.
 * В обычном режиме их реализуют компоненты клиента, в деморежиме — {@code DemoClient}.
 *
 * @param catalog поиск файлов в сетевом каталоге
 * @param transfers управление загрузками из каталога и получение их состояния
 * @param shares управление раздачами файлов
 * @param lifecycle запуск, остановка и получение состояния клиента
 * @param events подписка на события клиента
 * @param peerDownloads прямое скачивание файла у указанного пира
 */
public record ClientApis(
    CatalogApi catalog,
    TransferApi transfers,
    ShareApi shares,
    ClientLifecycle lifecycle,
    ClientEvents events,
    PeerDownloadApi peerDownloads
) {
}
