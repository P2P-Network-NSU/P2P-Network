package ru.nsu.p2p.demo;

import java.util.Optional;

/**
 * Режим работы демоклиента. Задаёт задержку ответа и позволяет
 * проверить обработку ошибок в интерфейсе.
 */
public enum DemoMode {
    FAST(120),
    SLOW(1_500),
    ERROR(300);

    /**
     * Возвращает задержку ответа для выбранного режима.
     *
     * @return задержка в миллисекундах
     */
    private final long delayMillis;

    DemoMode(long delayMillis) {
        this.delayMillis = delayMillis;
    }

    long delayMillis() {
        return delayMillis;
    }

    /**
     * Определяет режим демоклиента по первому аргументу {@code --demo}
     * или {@code --demo=...}. Флаги {@code --demo} и {@code --demo=fast}
     * выбирают {@link #FAST}, а {@code --demo=slow} и {@code --demo=error}
     * выбирают {@link #SLOW} и {@link #ERROR} соответственно.
     *
     * @param args аргументы командной строки
     * @return выбранный режим или пустой {@link Optional}, если деморежим не указан
     * @throws IllegalArgumentException если указан неизвестный режим
     */
    public static Optional<DemoMode> fromArgs(String[] args) {
        for (String arg : args) {
            if (arg.equals("--demo")) {
                return Optional.of(FAST);
            }
            if (arg.startsWith("--demo=")) {
                return Optional.of(switch (arg.substring("--demo=".length())) {
                    case "fast" -> FAST;
                    case "slow" -> SLOW;
                    case "error" -> ERROR;
                    default -> throw new IllegalArgumentException(
                        "Используйте --demo, --demo=slow или --demo=error"
                    );
                });
            }
        }
        return Optional.empty();
    }
}
