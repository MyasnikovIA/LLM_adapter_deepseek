package ru.miacomsoft.rdp.android_server.util;

import java.security.SecureRandom;

/**
 * Генератор сложных паролей, гарантированно проходящих проверки Outlook/DeepSeek:
 *   - латиница верхний/нижний регистр,
 *   - цифры,
 *   - спецсимволы (без кавычек и обратных слешей, чтобы не ломать JSON / CLI),
 *   - длина по умолчанию 14.
 *
 * Гарантирует наличие минимум по 2 символа каждого класса.
 */
public final class PasswordGenerator {

    private static final SecureRandom RND = new SecureRandom();

    public static final String LOWER   = "abcdefghijkmnopqrstuvwxyz"; // без l для читаемости
    public static final String UPPER   = "ABCDEFGHJKLMNPQRSTUVWXYZ";  // без I, O
    public static final String DIGITS  = "23456789";                  // без 0 и 1
    public static final String SPECIAL = "!@#$%^&*";

    private PasswordGenerator() {}

    /** Пароль по умолчанию (14 символов, все классы). */
    public static String generate() {
        return generate(14, true, true, true, true);
    }

    /** «Мягкий» пароль без спецсимволов (если сервис их не принимает). */
    public static String generateAlnum(int length) {
        return generate(length, true, true, true, false);
    }

    /**
     * Гибкая генерация.
     *
     * @param length     итоговая длина (>= 8, иначе автоматически поднимется до 8)
     * @param lower      включать строчные
     * @param upper      включать заглавные
     * @param digits     включать цифры
     * @param special    включать спецсимволы
     */
    public static String generate(int length,
                                  boolean lower, boolean upper,
                                  boolean digits, boolean special) {
        if (length < 8) length = 8;

        StringBuilder pool = new StringBuilder();
        if (lower)   pool.append(LOWER);
        if (upper)   pool.append(UPPER);
        if (digits)  pool.append(DIGITS);
        if (special) pool.append(SPECIAL);
        if (pool.length() == 0) pool.append(LOWER); // защита от вырожденного случая

        StringBuilder out = new StringBuilder(length);

        // гарантированно минимум по 2 из каждого разрешённого класса
        if (lower)   { out.append(pick(LOWER));   out.append(pick(LOWER)); }
        if (upper)   { out.append(pick(UPPER));   out.append(pick(UPPER)); }
        if (digits)  { out.append(pick(DIGITS));  out.append(pick(DIGITS)); }
        if (special) { out.append(pick(SPECIAL)); out.append(pick(SPECIAL)); }

        // добиваем случайными из общего пула до нужной длины
        while (out.length() < length) {
            out.append(pool.charAt(RND.nextInt(pool.length())));
        }

        // перемешиваем (Fisher-Yates)
        char[] arr = out.toString().toCharArray();
        for (int i = arr.length - 1; i > 0; i--) {
            int j = RND.nextInt(i + 1);
            char t = arr[i]; arr[i] = arr[j]; arr[j] = t;
        }
        return new String(arr);
    }

    private static char pick(String s) {
        return s.charAt(RND.nextInt(s.length()));
    }
}