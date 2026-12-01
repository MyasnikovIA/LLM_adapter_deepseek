package ru.miacomsoft.rdp.android_server.util;

import java.text.Normalizer;
import java.time.LocalDate;
import java.util.Locale;

/**
 * Утилиты для генерации email из русского имени.
 *
 * Пример:
 *   "Ольга Новикова"              -> "olga_novikova"
 *   "Ольга Новикова" + 1981       -> "olga_novikova1981"
 *   "Артём Волков"                -> "artem_volkov"
 *   "George Brown"                -> "george_brown"
 *
 * Внимание: в логине используется ТОЛЬКО "_" как разделитель слов.
 * Точка в email не генерируется (по требованию).
 */
public final class Translit {

    private Translit() {}

    private static final String[] RU = {
            "ё","ж","х","ц","ч","ш","щ","ю","я","ъ","ы","ь","э",
            "а","б","в","г","д","е","з","и","й","к","л","м","н","о","п","р","с","т","у","ф"
    };
    private static final String[] EN = {
            "yo","zh","kh","ts","ch","sh","shch","yu","ya","","y","","e",
            "a","b","v","g","d","e","z","i","y","k","l","m","n","o","p","r","s","t","u","f"
    };

    /** Транслитерирует любую строку: русские буквы -> латиница; остальное как есть (в нижний регистр). */
    public static String toLatin(String s) {
        if (s == null) return "";
        String src = Normalizer.normalize(s, Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "")
                .toLowerCase(Locale.ROOT);

        StringBuilder sb = new StringBuilder(src.length());
        for (int i = 0; i < src.length(); i++) {
            char c = src.charAt(i);
            boolean replaced = false;
            for (int k = 0; k < RU.length; k++) {
                if (c == RU[k].charAt(0)) {
                    sb.append(EN[k]);
                    replaced = true;
                    break;
                }
            }
            if (!replaced) sb.append(c);
        }
        return sb.toString();
    }

    /**
     * Собирает «человеко-читаемый» логин из ФИО.
     *  - убирает всё, кроме [a-z0-9], пробелы -> "_";
     *  - склеивает "имя_фамилия" (если частей >= 2);
     *  - если латиницы нет — возвращает "user".
     *
     * ВАЖНО: разделитель — "_" (не ".").
     */
    public static String makeLogin(String fullName) {
        if (fullName == null || fullName.isBlank()) return "user";
        String latin = toLatin(fullName).trim();

        // Убираем всё, что не буква/цифра/пробел
        latin = latin.replaceAll("[^a-z0-9\\s]", " ").trim();
        if (latin.isEmpty()) return "user";

        // Все пробелы -> "_" (в т.ч. множественные)
        latin = latin.replaceAll("\\s+", "_");

        return latin.isEmpty() ? "user" : latin;
    }

    /** Генерирует email в стиле @outlook.com: "имя_фамилияГГГГ@outlook.com". */
    public static String makeOutlookEmail(String fullName, int year,
                                          java.util.Collection<String> existing) {
        String login = makeLogin(fullName);
        if (year > 0) login = login + year;

        String candidate = login + "@outlook.com";
        if (existing == null || existing.isEmpty()) return candidate;

        String base = login;
        int n = 2;
        while (containsIgnoreCase(existing, candidate)) {
            candidate = base + "_" + (n++) + "@outlook.com";
        }
        return candidate;
    }

    /** То же, но без года: "имя_фамилия@outlook.com". */
    public static String makeOutlookEmail(String fullName,
                                          java.util.Collection<String> existing) {
        return makeOutlookEmail(fullName, 0, existing);
    }

    /** Год по умолчанию, если пользователь не задал. */
    public static int defaultYear() {
        return LocalDate.now().getYear();
    }

    private static boolean containsIgnoreCase(java.util.Collection<String> col, String s) {
        for (String x : col) {
            if (x != null && x.equalsIgnoreCase(s)) return true;
        }
        return false;
    }
}