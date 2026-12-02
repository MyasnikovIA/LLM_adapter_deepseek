package ru.miacomsoft.rdp.android_server.service;

import ru.miacomsoft.rdp.android_server.blitz.LaunchedBrowserRegistry;
import ru.miacomsoft.rdp.android_server.config.Config;
import ru.miacomsoft.rdp.android_server.model.Account;
import ru.miacomsoft.rdp.android_server.server.PluginConstants;

import java.io.File;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Запуск Chrome для конкретного аккаунта.
 *
 * ИЗМЕНЕНИЕ (поддержка нескольких расширений):
 *   extensionDir в Account/Config теперь может содержать несколько
 *   каталогов. Все они передаются в Chrome через
 *     --load-extension=<p1,p2,...>
 *     --disable-extensions-except=<p1,p2,...>
 *
 *   Приоритет источников (как и раньше):
 *     1) Account.extensionDir (per-account override);
 *        - null      → наследовать из Config.getExtensionDirs();
 *        - []        → явный отказ (без расширений);
 *        - [a] или [a,b…] → использовать эти каталоги;
 *     2) Config.getExtensionDirs();
 *     3) -Dds.extension.dir (системное свойство, один каталог).
 *
 * ВАЖНОЕ ОГРАНИЧЕНИЕ CHROME 137+:
 *   Стабильный Chrome (Stable) ПОЛНОСТЬЮ игнорирует --load-extension.
 *   Если задан хотя бы один каталог расширения, а chromePath указывает
 *   на стабильный Chrome — мы либо переключаемся на CFT, либо бросаем
 *   IOException с инструкцией.
 */
public class BrowserLauncher {

    /** Известные пути к Chrome for Testing. */
    private static final String[] CFT_CANDIDATES = {
            "C:\\ChromeForTesting\\chrome-win64\\chrome.exe",
            "C:\\Chrome for Testing\\chrome-win64\\chrome.exe",
            System.getenv("LOCALAPPDATA") != null
                    ? System.getenv("LOCALAPPDATA") + "\\ChromeForTesting\\chrome-win64\\chrome.exe"
                    : null
    };

    public static Process launch(Account acc) throws IOException {
        String url = (acc.url == null || acc.url.isBlank())
                ? Account.DEFAULT_URL : acc.url;
        url = withBridgeParams(url, acc);
        return exec(acc, "--app=" + url);
    }

    public static Process launchForSetup(Account acc) throws IOException {
        String url = (acc.url == null || acc.url.isBlank())
                ? Account.DEFAULT_URL : acc.url;
        url = withBridgeParams(url, acc);
        return exec(acc, url);
    }

    public static Process openUrl(Account acc, String url) throws IOException {
        if (url == null || url.isBlank()) url = Account.DEFAULT_URL;
        url = withBridgeParams(url, acc);
        return exec(acc, url);
    }

    public static String withBridgeParams(String url, Account acc) {
        if (url == null) return url;
        try {
            String plugin = PluginConstants.pluginBaseUrl();
            String ollama = PluginConstants.ollamaBaseUrl();
            String sep    = url.contains("?") ? "&" : "?";

            String accId  = acc != null && acc.id    != null
                    ? URLEncoder.encode(acc.id,    StandardCharsets.UTF_8) : "";
            String email  = acc != null && acc.email != null
                    ? URLEncoder.encode(acc.email, StandardCharsets.UTF_8) : "";
            String br     = URLEncoder.encode(plugin, StandardCharsets.UTF_8);
            String ol     = URLEncoder.encode(ollama, StandardCharsets.UTF_8);

            return url + sep
                    + "bridge="    + br
                    + "&ollama="   + ol
                    + "&accountId=" + accId
                    + "&email="    + email;
        } catch (Exception e) {
            return url;
        }
    }

    public static String resolvedProfileDir(Account acc) throws IOException {
        if (acc.profileDir != null && !acc.profileDir.isBlank()) {
            return acc.profileDir.trim();
        }
        if (acc.email != null && !acc.email.isBlank()) {
            String safe = acc.email.trim().replaceAll("[^A-Za-z0-9._@\\-]", "_");
            return "C:\\ChromeForTesting\\Chrome_Profiles\\" + safe;
        }
        throw new IOException(
                "Не задан ни profileDir, ни email — не могу определить профиль Chrome.");
    }

    public static String resolveChromePath(Account acc) {
        if (acc != null && acc.chromePath != null && !acc.chromePath.isBlank()) {
            return acc.chromePath.trim();
        }
        try {
            String cfg = Config.get().getChromePath();
            if (cfg != null && !cfg.isBlank()) return cfg.trim();
        } catch (Exception ignored) {}
        return Account.DEFAULT_CHROME;
    }

    /**
     * BACKWARD-COMPAT: возвращает ПЕРВЫЙ каталог расширения (или "").
     * Для нового кода используйте {@link #resolveExtensionDirs(Account)}.
     */
    public static String resolveExtensionDir(Account acc) {
        List<String> list = resolveExtensionDirs(acc);
        return list.isEmpty() ? "" : list.get(0);
    }

    /**
     * Полный список каталогов расширений с учётом:
     *   1) Account.extensionDir (per-account override):
     *        null  → наследовать из Config;
     *        []    → явный отказ (пустой список);
     *        [a…]  → использовать (только существующие каталоги);
     *   2) Config.getExtensionDirs() (если не задано в Account);
     *   3) -Dds.extension.dir (системное свойство, один каталог).
     *
     * Возвращает только существующие каталоги. Никогда не null.
     */
    public static List<String> resolveExtensionDirs(Account acc) {
        // 1) per-account override
        if (acc != null && acc.extensionDir != null) {
            if (acc.extensionDir.isEmpty()) {
                return Collections.emptyList(); // явный отказ
            }
            return filterExisting(acc.extensionDir);
        }

        // 2) глобальные настройки
        try {
            List<String> cfgList = Config.get().getExtensionDirs();
            if (cfgList != null && !cfgList.isEmpty()) {
                return filterExisting(cfgList);
            }
        } catch (Exception ignored) {}

        // 3) системное свойство (один каталог)
        String sys = System.getProperty("ds.extension.dir");
        if (sys != null && !sys.isBlank()) {
            return filterExisting(Collections.singletonList(sys.trim()));
        }
        return Collections.emptyList();
    }

    /** Оставляет только существующие каталоги, чистит пустые/невалидные. */
    private static List<String> filterExisting(List<String> dirs) {
        if (dirs == null || dirs.isEmpty()) return Collections.emptyList();
        List<String> out = new ArrayList<>();
        for (String d : dirs) {
            if (d == null) continue;
            String t = d.trim();
            if (t.isEmpty()) continue;
            File f = new File(t);
            if (f.isDirectory()) {
                out.add(f.getAbsolutePath());
            } else {
                System.err.println("[BrowserLauncher] extension dir not found (skip): " + t);
            }
        }
        return out;
    }

    public static boolean isChromeForTesting(String chromePath) {
        if (chromePath == null) return false;
        String lower = chromePath.toLowerCase();
        return lower.contains("chrome for testing")
                || lower.contains("chrome-win64")
                || lower.contains("chrome-win32")
                || lower.contains("chromium");
    }

    public static String findChromeForTesting() {
        for (String c : CFT_CANDIDATES) {
            if (c == null) continue;
            File f = new File(c);
            if (f.isFile() && f.canExecute()) return f.getAbsolutePath();
        }
        return null;
    }

    /**
     * Добавляет в командную строку флаги --load-extension и
     * --disable-extensions-except для ВСЕХ каталогов расширений.
     */
    private static void appendExtensionArgs(List<String> cmd, Account acc) {
        List<String> extDirs = resolveExtensionDirs(acc);
        if (extDirs.isEmpty()) return;

        // Chrome принимает список путей через запятую
        String joined = String.join(",", extDirs);
        cmd.add("--load-extension=" + joined);
        cmd.add("--disable-extensions-except=" + joined);
        System.out.println("[BrowserLauncher] extensions loaded (" + extDirs.size() + "):");
        for (String d : extDirs) {
            System.out.println("[BrowserLauncher]   • " + d);
        }
    }

    private static Process exec(Account acc, String extraArg) throws IOException {
        String chromePath = resolveChromePath(acc);
        List<String> extDirs = resolveExtensionDirs(acc);
        boolean extRequired = !extDirs.isEmpty();

        // --- КРИТИЧЕСКАЯ ПРОВЕРКА: Stable Chrome не поддерживает расширения из CLI ---
        if (extRequired && !isChromeForTesting(chromePath)) {
            String cft = findChromeForTesting();
            if (cft != null) {
                System.err.println("[BrowserLauncher] ⚠ Указан стабильный Chrome. Авто-переключение на CFT: " + cft);
                chromePath = cft;
            } else {
                throw new IOException(
                        "КРИТИЧЕСКАЯ ОШИБКА: В вашей системе используется стабильный Chrome.\n" +
                                "Начиная с версии 137, Google ЗАПРЕТИЛ автоматическую загрузку расширений через аргументы командной строки (--load-extension).\n\n" +
                                "Что делать?\n" +
                                "1. Скачайте Chrome for Testing:\n" +
                                "   https://googlechromelabs.github.io/chrome-for-testing/\n" +
                                "2. Распакуйте в папку C:\\ChromeForTesting\\chrome-win64\\\n" +
                                "3. В Настройках приложения укажите путь: C:\\ChromeForTesting\\chrome-win64\\chrome.exe\n\n" +
                                "Либо очистите список «Каталог расширений» у аккаунта (тогда плагин не будет подключаться)."
                );
            }
        }

        if (chromePath == null || chromePath.isBlank()) {
            throw new IOException("Не задан путь к chrome.exe");
        }

        File chrome = new File(chromePath);
        if (!chrome.exists()) {
            throw new IOException("chrome.exe не найден: " + chrome.getAbsolutePath());
        }

        String profile = resolvedProfileDir(acc);

        List<String> cmd = new ArrayList<>();
        cmd.add(chrome.getAbsolutePath());
        cmd.add("--user-data-dir=" + profile);
        cmd.add("--no-first-run");
        cmd.add("--no-default-browser-check");

        appendExtensionArgs(cmd, acc);

        if (extraArg != null) cmd.add(extraArg);

        System.out.println("[BrowserLauncher] account  = "
                + (acc.email == null ? acc.id : acc.email));
        System.out.println("[BrowserLauncher] chrome   = " + chrome.getAbsolutePath());
        System.out.println("[BrowserLauncher] cmd      = " + cmd);

        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(true);
        pb.redirectOutput(ProcessBuilder.Redirect.DISCARD);
        Process p = pb.start();

        try {
            if (acc.id != null) {
                LaunchedBrowserRegistry.registerLaunch(acc.id, profile);
            }
        } catch (Exception e) {
            System.err.println("[BrowserLauncher] LaunchedBrowserRegistry.registerLaunch failed: "
                    + e.getMessage());
        }

        return p;
    }
}