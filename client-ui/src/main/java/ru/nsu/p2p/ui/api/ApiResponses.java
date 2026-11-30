package ru.nsu.p2p.ui.api;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;
import java.util.function.BiConsumer;
import java.util.function.Supplier;
import javafx.application.Platform;

/**
 * Обрабатывает ответы API в потоке JavaFX и формирует сообщения об ошибках.
 */
public final class ApiResponses {

    /** Ставит задачи в очередь потока JavaFX через {@link Platform#runLater(Runnable)}. */
    public static final Executor FX_THREAD = Platform::runLater;

    private ApiResponses() {
    }

    /**
     * Вызывает операцию в текущем потоке и обрабатывает её результат в потоке JavaFX.
     * Передаёт в один обработчик как исключение при вызове API, так и ошибку при
     * завершении операции. Снимает обёртки {@link CompletionException}.
     *
     * @param <T> тип результата операции
     * @param operation вызов API, возвращающий {@link CompletionStage}
     * @param complete обработчик результата и ошибки. При успехе ошибка равна {@code null}
     */
    public static <T> void request(
            Supplier<CompletionStage<T>> operation, BiConsumer<T, Throwable> complete
    ) {
        CompletionStage<T> response;
        try {
            response = operation.get();
        } catch (RuntimeException error) {
            response = CompletableFuture.failedFuture(error);
        }
        response.whenCompleteAsync((value, error) -> {
            while (error instanceof CompletionException && error.getCause() != null) {
                error = error.getCause();
            }
            complete.accept(value, error);
        }, FX_THREAD);
    }

    /**
     * Возвращает сообщение об ошибке для интерфейса.
     * Для {@link UnsupportedOperationException} сообщает, что функция пока
     * не подключена. Если у исключения нет текста, возвращает общее сообщение.
     *
     * @param error исключение операции
     * @return текст ошибки для пользователя
     */
    public static String message(Throwable error) {
        if (error instanceof UnsupportedOperationException) {
            return "Функция пока не подключена";
        }

        String message = error.getMessage();
        return message == null || message.isBlank() ? "Операция завершилась ошибкой" : message;
    }
}