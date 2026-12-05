package ru.nsu.p2p.common.api;

import java.util.List;
import java.util.concurrent.CompletionStage;
import ru.nsu.p2p.common.transfer.PublishRequest;
import ru.nsu.p2p.common.transfer.ShareSnapshot;

/**
 * API для управления исходящими передачами (раздачей файлов).
 */
public interface ShareApi {

    /**
     * Публикует новый локальный файл в сеть.
     * Ядро вычислит хеши, создаст манифест и отправит PublishFileRequest на Трекер.
     */
    CompletionStage<ShareSnapshot> publish(PublishRequest request);

    /**
     * Начинает раздачу файла, который был ранее скачан через TransferApi.
     */
    CompletionStage<ShareSnapshot> shareDownloaded(String transferId);

    /**
     * Останавливает раздачу файла. Трекер будет уведомлен, что мы больше не являемся источником.
     */
    CompletionStage<ShareSnapshot> stopShare(String shareId);

    /**
     * Возобновляет локальную раздачу и возвращает снимок её состояния. Если раздача уже активна,
     * её ревизия сохраняется.
     */
    CompletionStage<ShareSnapshot> resumeShare(String shareId);

    /**
     * Возвращает снимки всех известных локальных раздач, включая приостановленные.
     * Читает текущий каталог раздач без сканирования shared.
     */
    CompletionStage<List<ShareSnapshot>> listShares();

    /**
     * Сканирует каталог {@code shared}, регистрирует новые файлы для раздачи
     * и возвращает снимки всех известных локальных раздач.
     *
     * <p>Новый файл по умолчанию начинает раздаваться. Повторное сканирование
     * сохраняет идентификатор и состояние ранее зарегистрированной раздачи,
     * в том числе если пользователь её приостановил.
     *
     * <p>Операция обнаруживает добавленные файлы. Удаление или замену
     * ранее зарегистрированного файла по тому же пути она не обрабатывает.
     *
     * @return асинхронный результат со списком снимков после сканирования.
     *         При ошибке сканирования или регистрации результат завершается
     *         с исключением.
     * @see #listShares()
     */
    CompletionStage<List<ShareSnapshot>> refreshShares();
}
