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
import java.util.List;

/**
 * Запуск Chrome для конкретного аккаунта.
 *
 * ВАЖНОЕ ОГРАНИЧЕНИЕ CHROME 137+:
 *   Стабильный Chrome (Stable) ПОЛНОСТЬЮ игнорирует --load-extension.
 *   Никакие обходные флаги (--disable-features и т.д.) больше не работают.
 *   Единственный вариант — использовать Chrome for Testing (CFT) или Chromium.
 *
 *   Поэтому, если задан extensionDir, но chromePath указывает на стабильный
 *   Chrome (Program Files), мы принудительно ищем CFT:
 *     • Если нашли — используем CFT.
 *     • Если НЕ нашли — выбрасываем IOException с четкой инструкцией.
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

    public static String resolveExtensionDir(Account acc) {
        if (acc != null && acc.extensionDir != null) {
            return acc.extensionDir.trim();
        }
        try {
            String cfg = Config.get().getExtensionDir();
            if (cfg != null && !cfg.isBlank()) return cfg.trim();
        } catch (Exception ignored) {}
        String sys = System.getProperty("ds.extension.dir");
        if (sys != null && !sys.isBlank()) return sys.trim();
        return "";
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

    private static void appendExtensionArgs(List<String> cmd, Account acc) {
        String extDir = resolveExtensionDir(acc);
        if (extDir.isEmpty()) return;

        File f = new File(extDir);
        if (!f.isDirectory()) {
            throw new RuntimeException("[BrowserLauncher] extension dir not found: " + extDir);
        }

        String abs = f.getAbsolutePath();
        cmd.add("--load-extension=" + abs);
        cmd.add("--disable-extensions-except=" + abs);
        System.out.println("[BrowserLauncher] extension loaded: " + abs);
    }

    private static Process exec(Account acc, String extraArg) throws IOException {
        String chromePath = resolveChromePath(acc);
        String extDir     = resolveExtensionDir(acc);
        boolean extRequired = !extDir.isEmpty();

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
                                "Либо снимите галочку «Использовать каталог из настроек» у аккаунта (тогда плагин не будет подключаться)."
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