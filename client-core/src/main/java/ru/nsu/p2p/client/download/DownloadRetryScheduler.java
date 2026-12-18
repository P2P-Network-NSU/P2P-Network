package ru.nsu.p2p.client.download;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import ru.nsu.p2p.client.error.ClientOperationExceptions;

/**
 * Периодически инициирует проверку загрузок, ожидающих
 * появления доступных источников.
 *
 * <p>Использует собственный однопоточный планировщик
 * с фиксированной задержкой между завершением предыдущей
 * проверки и началом следующей.
 *
 * <p>Ошибка отдельной проверки регистрируется в журнале
 * и не прекращает последующие запуски.
 *
 * <p>Владеет внутренним исполнителем и требует закрытия
 * при завершении работы ядра.
 */
public final class DownloadRetryScheduler implements AutoCloseable {

    private static final System.Logger LOGGER =
        System.getLogger(DownloadRetryScheduler.class.getName());

    private final Runnable retryOperation;
    private final ScheduledExecutorService scheduler;

    private boolean started;
    private boolean closed;

    public DownloadRetryScheduler(Runnable retryOperation) {
        this.retryOperation = Objects.requireNonNull(retryOperation);

        this.scheduler = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform()
                .name("download-retry-scheduler")
                .factory()
        );
    }

    public synchronized void start(Duration interval) {
        validateInterval(interval);

        if (closed) {
            throw ClientOperationExceptions.createInvalidStateException(
                "Планировщик повторных загрузок уже закрыт"
            );
        }

        if (started) {
            throw ClientOperationExceptions.createInvalidStateException(
                "Планировщик повторных загрузок уже запущен"
            );
        }

        long delay = interval.toNanos();

        scheduler.scheduleWithFixedDelay(
            this::retrySafely,
            delay,
            delay,
            TimeUnit.NANOSECONDS
        );

        started = true;
    }

    public synchronized void stop() {
        if (closed) {
            return;
        }

        closed = true;
        scheduler.shutdown();
    }

    private void retrySafely() {
        try {
            retryOperation.run();
        } catch (RuntimeException e) {
            LOGGER.log(
                System.Logger.Level.WARNING,
                "Ошибка повторного запуска ожидающих загрузок",
                e
            );
        }
    }

    private static void validateInterval(Duration interval) {
        if (interval == null
            || interval.isZero()
            || interval.isNegative()) {
            throw ClientOperationExceptions.createInvalidArgumentException(
                "Интервал повторного поиска пиров должен быть положительным"
            );
        }
    }

    @Override
    public void close() {
        stop();
        scheduler.close();
    }
}