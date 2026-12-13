package ru.nsu.p2p.ui.format;

/**
 * Содержит методы форматирования размеров файлов
 * и скорости передачи данных для отображения в интерфейсе.
 * Использует двоичные единицы измерения.
 */
public final class DataSizeFormatters {
    private static final long BYTES_PER_KIB = 1024;
    private static final long BYTES_PER_MIB = BYTES_PER_KIB * BYTES_PER_KIB;

    private DataSizeFormatters() {
    }

    /**
     * Преобразует размер из байтов в мебибайты (МиБ)
     * с точностью до трёх знаков после запятой.
     *
     * @param bytes размер в байтах
     * @return отформатированное значение без обозначения единицы измерения
     */
    public static String formatMiBValue(long bytes) {
        return String.format("%.3f", toMiB(bytes));
    }

    /**
     * Форматирует скорость передачи данных, автоматически выбирая
     * единицу измерения в зависимости от величины значения.
     *
     * @param bytesPerSecond скорость передачи в байтах в секунду
     * @return строка со скоростью в Б/с, КиБ/с или МиБ/с
     */
    public static String formatSpeed(long bytesPerSecond) {
        if (bytesPerSecond < BYTES_PER_KIB) {
            return bytesPerSecond + " Б/с";
        }

        if (bytesPerSecond < BYTES_PER_MIB) {
            return String.format(
                    "%.1f КиБ/с", (double) bytesPerSecond / BYTES_PER_KIB
            );
        }

        return String.format("%.1f МиБ/с", toMiB(bytesPerSecond));
    }

    private static double toMiB(long bytes) {
        return (double) bytes / BYTES_PER_MIB;
    }
}