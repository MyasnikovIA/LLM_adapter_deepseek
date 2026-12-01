package ru.miacomsoft.rdp.android_server.blitz;

import org.json.JSONArray;
import org.json.JSONObject;
import ru.miacomsoft.rdp.android_server.bridge.CommandDispatcher;
import ru.miacomsoft.rdp.android_server.bridge.ConsoleWriter;
import ru.miacomsoft.rdp.android_server.config.Config;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Реестр ЗАПУЩЕННЫХ браузеров (не путать с PluginRegistry —
 * там только те, в которых плагин зарегистрировался).
 *
 * Один запуск = один аккаунт = один профиль Chrome.
 *
 * ИСПРАВЛЕНО (главная причина «запрос не попал в чат»):
 *   Раньше tick() при провале плагина вызывал только
 *   BlitzAccountManager.onPluginMissingDeferred(...) / onTabClosedDeferred(...),
 *   которые помечали аккаунт, но НЕ трогали CommandDispatcher.
 *
 *   В результате: если плагин не подключился (stable Chrome 137+ игнорирует
 *   --load-extension), а в очереди уже была команда от Ollama — она
 *   оставалась висеть. Запрос к LLM «молчал» до 10-минутного MAX_WAIT_MS
 *   (или до 120-секундного watchdog).
 *
 *   Теперь tick() при провале плагина дополнительно вызывает
 *   CommandDispatcher.onBrowserFailedForAccount(accountId, reason),
 *   который:
 *     • возвращает активную команду в очередь;
 *     • зовёт BlitzAccountManager.ensureStarted() — запускает следующий аккаунт;
 *     • планирует повторную отправку через 3 сек.
 *
 *   Help-текст обновлён: главная причина провала — stable Chrome,
 *   решение — Chrome for Testing (а не «включите режим разработчика»).
 */
public final class LaunchedBrowserRegistry {

    /** Сколько ждём регистрации плагина после запуска браузера. */
    public static final long PLUGIN_WAIT_TIMEOUT_MS = 60_000L;

    /** После регистрации — сколько терпим отсутствие heartbeat. */
    public static final long HEARTBEAT_STALE_MS = 90_000L;

    public static final class LaunchedEntry {
        public final String accountId;
        public final String profileDir;
        public final long   launchedAt = System.currentTimeMillis();

        public volatile String  tabId                = null;
        public volatile long    pluginRegisteredAt   = 0L;
        public volatile long    lastHeartbeatAt      = 0L;
        public volatile boolean closed               = false;
        public volatile boolean pluginMissingNotified = false;
        public volatile boolean staleNotified        = false;

        /** Плагин хоть раз подключался за время жизни этой записи. */
        public volatile boolean pluginEverSeen       = false;

        LaunchedEntry(String accountId, String profileDir) {
            this.accountId  = accountId;
            this.profileDir = profileDir == null ? "" : profileDir;
        }

        public boolean isAlive() {
            return !closed;
        }

        public boolean isPluginPresent() {
            return pluginRegisteredAt > 0L && !closed;
        }

        public boolean isPluginStale() {
            if (!isPluginPresent()) return false;
            if (lastHeartbeatAt == 0L) {
                return System.currentTimeMillis() - pluginRegisteredAt > HEARTBEAT_STALE_MS;
            }
            return System.currentTimeMillis() - lastHeartbeatAt > HEARTBEAT_STALE_MS;
        }

        public long msSinceLaunch() {
            return System.currentTimeMillis() - launchedAt;
        }

        public long msSinceHeartbeat() {
            return lastHeartbeatAt == 0L ? -1L
                    : System.currentTimeMillis() - lastHeartbeatAt;
        }

        public String pluginStatus() {
            if (closed)              return "CLOSED";
            if (!isPluginPresent())  return "PLUGIN_MISSING";
            if (isPluginStale())     return "PLUGIN_STALE";
            return "PLUGIN_OK";
        }

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            o.put("accountId",         accountId);
            o.put("profileDir",        profileDir);
            o.put("tabId",             tabId == null ? JSONObject.NULL : tabId);
            o.put("launchedAt",        launchedAt);
            o.put("pluginRegisteredAt", pluginRegisteredAt == 0
                    ? JSONObject.NULL : pluginRegisteredAt);
            o.put("lastHeartbeatAt",   lastHeartbeatAt == 0
                    ? JSONObject.NULL : lastHeartbeatAt);
            o.put("closed",            closed);
            o.put("pluginEverSeen",    pluginEverSeen);
            o.put("pluginStatus",      pluginStatus());
            o.put("msSinceLaunch",     msSinceLaunch());
            o.put("msSinceHeartbeat",  msSinceHeartbeat());
            return o;
        }
    }

    private static final Map<String, LaunchedEntry> byAccountId = new ConcurrentHashMap<>();

    private LaunchedBrowserRegistry() {}

    // ============================================================
    //  Регистрация запуска
    // ============================================================
    public static LaunchedEntry registerLaunch(String accountId, String profileDir) {
        if (accountId == null || accountId.isBlank()) return null;

        LaunchedEntry existing = byAccountId.get(accountId);
        if (existing != null && existing.isAlive()) {
            System.out.println("[LAUNCH] уже запущен: account=" + accountId
                    + " status=" + existing.pluginStatus()
                    + " (повторный registerLaunch пропущен)");
            return existing;
        }

        LaunchedEntry e = new LaunchedEntry(accountId, profileDir);
        byAccountId.put(accountId, e);

        ConsoleWriter cw = ConsoleWriter.get();
        cw.ensureNewline();
        System.out.println("[LAUNCH] ▶ запуск браузера: account=" + accountId);
        if (profileDir != null && !profileDir.isEmpty()) {
            System.out.println("[LAUNCH]   профиль: " + profileDir);
        }
        System.out.println("[LAUNCH]   ожидание подключения плагина (макс "
                + (PLUGIN_WAIT_TIMEOUT_MS / 1000) + " сек)…");
        System.out.println("[LAUNCH]   если плагин не установлен — см. подсказку ниже");
        System.out.print("> "); System.out.flush();
        return e;
    }

    // ============================================================
    //  Плагин подключился / heartbeat / закрытие
    // ============================================================
    public static void markPluginPresent(String accountId, String tabId) {
        if (accountId == null) return;
        LaunchedEntry e = byAccountId.get(accountId);
        if (e == null) {
            e = registerLaunch(accountId, null);
        }
        if (e == null) return;

        boolean wasPresent = e.isPluginPresent();

        e.tabId              = tabId;
        e.pluginRegisteredAt = System.currentTimeMillis();
        e.lastHeartbeatAt    = e.pluginRegisteredAt;
        e.pluginMissingNotified = false;
        e.staleNotified         = false;
        e.pluginEverSeen        = true;

        if (!wasPresent) {
            ConsoleWriter cw = ConsoleWriter.get();
            cw.ensureNewline();
            System.out.println("[LAUNCH] ✅ плагин подключён: account=" + accountId
                    + " tab=" + (tabId == null ? "?" : tabId));
            System.out.println("[LAUNCH]   ожидание ответа: OK");
            System.out.print("> "); System.out.flush();
        }
    }

    public static void markHeartbeat(String accountId) {
        if (accountId == null) return;
        LaunchedEntry e = byAccountId.get(accountId);
        if (e != null) {
            e.lastHeartbeatAt = System.currentTimeMillis();
            e.staleNotified   = false;
        }
    }

    public static void markClosed(String accountId) {
        if (accountId == null) return;
        LaunchedEntry e = byAccountId.get(accountId);
        if (e == null) return;
        if (e.closed) return;
        e.closed = true;

        ConsoleWriter cw = ConsoleWriter.get();
        cw.ensureNewline();
        System.out.println("[LAUNCH] ■ закрыт: account=" + accountId);
        System.out.print("> "); System.out.flush();
    }

    // ============================================================
    //  Чтение
    // ============================================================
    public static LaunchedEntry get(String accountId) {
        return accountId == null ? null : byAccountId.get(accountId);
    }

    public static boolean isPluginPresent(String accountId) {
        LaunchedEntry e = get(accountId);
        return e != null && e.isPluginPresent() && !e.isPluginStale();
    }

    public static boolean wasLaunched(String accountId) {
        LaunchedEntry e = get(accountId);
        return e != null && e.isAlive();
    }

    public static boolean pluginEverSeenForAccount(String accountId) {
        LaunchedEntry e = get(accountId);
        return e != null && e.pluginEverSeen;
    }

    public static boolean hasReadyPlugin() {
        for (LaunchedEntry e : byAccountId.values()) {
            if (e.isAlive() && e.isPluginPresent() && !e.isPluginStale()) {
                return true;
            }
        }
        return false;
    }

    public static List<LaunchedEntry> snapshot() {
        return new ArrayList<>(byAccountId.values());
    }

    public static JSONArray toJson() {
        JSONArray arr = new JSONArray();
        for (LaunchedEntry e : byAccountId.values()) arr.put(e.toJson());
        return arr;
    }

    // ============================================================
    //  Watchdog
    // ============================================================
    /**
     * Вызывать раз в 10–15 секунд из Main.
     *
     * ПРИНЦИПИАЛЬНОЕ ИЗМЕНЕНИЕ (фикс «запрос не попал в чат»):
     *   При провале плагина tick() теперь делает ДВЕ вещи:
     *     1) помечает аккаунт как пропущенный (deferred);
     *     2) вызывает CommandDispatcher.onBrowserFailedForAccount(...) —
     *        это возвращает активную команду из Ollama в очередь и
     *        просит BlitzAccountManager.ensureStarted() запустить
     *        следующий аккаунт.
     *
     *   Раньше был только (1). Команда в CommandDispatcher'е висела,
     *   запрос к Ollama не выполнялся.
     *
     *   • Плагин вообще не подключился за PLUGIN_WAIT_TIMEOUT_MS →
     *       markClosed + печать инструкции + (1) + (2).
     *   • Плагин был, но heartbeat устарел → markClosed + (1) + (2).
     */
    public static void tick() {
        for (LaunchedEntry e : byAccountId.values()) {
            if (!e.isAlive()) continue;

            // 1) плагин вообще не подключался
            if (e.pluginRegisteredAt == 0L
                    && !e.pluginMissingNotified
                    && e.msSinceLaunch() > PLUGIN_WAIT_TIMEOUT_MS) {
                e.pluginMissingNotified = true;
                markClosed(e.accountId);

                printPluginMissingHelp(e);

                try {
                    // DEFERRED: только помечаем аккаунт (не запускаем следующий)
                    BlitzAccountManager.onPluginMissingDeferred(e.accountId);
                } catch (Exception ex) {
                    System.err.println("[LAUNCH] onPluginMissingDeferred failed: "
                            + ex.getMessage());
                }

                try {
                    // НОВОЕ: уведомить CommandDispatcher — вернуть активную команду
                    // в очередь и попросить ensureStarted() запустить следующий аккаунт.
                    CommandDispatcher.onBrowserFailedForAccount(
                            e.accountId, "plugin-missing (stable Chrome?)");
                } catch (Exception ex) {
                    System.err.println("[LAUNCH] dispatcher.onBrowserFailedForAccount failed: "
                            + ex.getMessage());
                }
                continue;
            }

            // 2) плагин был, heartbeat устарел
            if (e.isPluginPresent() && e.isPluginStale() && !e.staleNotified) {
                e.staleNotified = true;
                markClosed(e.accountId);

                ConsoleWriter cw = ConsoleWriter.get();
                cw.ensureNewline();
                System.out.println("[LAUNCH] ⚠ плагин «замолчал»: account="
                        + e.accountId
                        + " (нет heartbeat " + e.msSinceHeartbeat() + " мс)");
                System.out.println("[LAUNCH]   вероятно, вкладка закрыта или браузер убит");
                System.out.println("[LAUNCH]   следующий браузер запустится по запросу в LLM");
                System.out.print("> "); System.out.flush();

                try {
                    BlitzAccountManager.onTabClosedDeferred(e.accountId);
                } catch (Exception ex) {
                    System.err.println("[LAUNCH] onTabClosedDeferred(stale) failed: "
                            + ex.getMessage());
                }

                try {
                    CommandDispatcher.onBrowserFailedForAccount(
                            e.accountId, "plugin-stale (heartbeat timeout)");
                } catch (Exception ex) {
                    System.err.println("[LAUNCH] dispatcher.onBrowserFailedForAccount failed: "
                            + ex.getMessage());
                }
            }
        }
    }

    /**
     * Подробная инструкция «что делать, если плагин не подключился».
     * ОБНОВЛЕНО: главная причина — stable Chrome 137+, а не «включите
     * режим разработчика». Решение — Chrome for Testing.
     */
    private static void printPluginMissingHelp(LaunchedEntry e) {
        String extDir = "";
        try { extDir = Config.get().getExtensionDir(); } catch (Exception ignored) {}

        String chromePath = "";
        try { chromePath = Config.get().getChromePath(); } catch (Exception ignored) {}

        boolean looksStable = chromePath != null
                && chromePath.toLowerCase().contains("program files")
                && !chromePath.toLowerCase().contains("chrome for testing")
                && !chromePath.toLowerCase().contains("chrome-win64");

        ConsoleWriter cw = ConsoleWriter.get();
        cw.ensureNewline();
        System.out.println();
        System.out.println("╔══════════════════════════════════════════════════════════╗");
        System.out.println("║  ❌ ПЛАГИН НЕ ПОДКЛЮЧИЛСЯ                                 ║");
        System.out.println("╠══════════════════════════════════════════════════════════╣");
        System.out.println("║  Аккаунт: " + padRight(e.accountId, 48) + "║");
        System.out.println("║  Профиль: " + padRight(shorten(e.profileDir, 48), 48) + "║");
        System.out.println("║  Ждали:   " + (PLUGIN_WAIT_TIMEOUT_MS / 1000) + " сек с момента запуска" + padRight("", 30) + "║");

        if (looksStable) {
            System.out.println("╠══════════════════════════════════════════════════════════╣");
            System.out.println("║  ⚠ ГЛАВНАЯ ПРИЧИНА: используется STABLE Chrome.          ║");
            System.out.println("║     Начиная с Chrome 137 --load-extension ИГНОРИРУЕТСЯ.  ║");
            System.out.println("║     В итоге плагин не загружается, вкладка не            ║");
            System.out.println("║     регистрируется, а --disable-extensions-except        ║");
            System.out.println("║     при этом честно отключает ВСЕ расширения профиля.    ║");
        }

        System.out.println("╠══════════════════════════════════════════════════════════╣");
        System.out.println("║  Что делать:                                             ║");
        System.out.println("║                                                          ║");

        if (looksStable) {
            System.out.println("║  1. Скачайте Chrome for Testing:                         ║");
            System.out.println("║     https://googlechromelabs.github.io/chrome-for-testing║");
            System.out.println("║                                                          ║");
            System.out.println("║  2. Распакуйте, например, в:                             ║");
            System.out.println("║     C:\\ChromeForTesting\\chrome-win64\\chrome.exe          ║");
            System.out.println("║                                                          ║");
            System.out.println("║  3. Откройте ⚙ Настройки → chrome.exe (Windows) →        ║");
            System.out.println("║     укажите путь к chrome.exe из Chrome for Testing      ║");
            System.out.println("║                                                          ║");
            System.out.println("║  4. Повторите запрос — браузер запустится с CFT,         ║");
            System.out.println("║     плагин загрузится автоматически, запрос уйдёт в чат. ║");
        } else {
            System.out.println("║  1. Проверьте, что расширение установлено:               ║");
            System.out.println("║     chrome://extensions/  (включите «Режим разработчика»)║");
            System.out.println("║                                                          ║");
            if (extDir != null && !extDir.isEmpty()) {
                System.out.println("║  2. Нажмите «Загрузить распакованное» и укажите:         ║");
                System.out.println("║     " + padRight(shorten(extDir, 50), 50) + "║");
            } else {
                System.out.println("║  2. В Настройках задайте «Каталог расширения»            ║");
            }
            System.out.println("║                                                          ║");
            System.out.println("║  3. Убедитесь, что расширение включено (тумблер ON)      ║");
            System.out.println("║                                                          ║");
            System.out.println("║  4. Перезагрузите вкладку chat.deepseek.com (F5)          ║");
            System.out.println("║     — плагин зарегистрируется на 11435 автоматически     ║");
            System.out.println("║                                                          ║");
            System.out.println("║  5. Если не помогло — консоль Chrome (F12) на вкладке    ║");
            System.out.println("║     chat.deepseek.com: ищите [DS-INTERCEPT]              ║");
        }

        System.out.println("║                                                          ║");
        System.out.println("║  ▸ Аккаунт помечен пропущенным, активная команда         ║");
        System.out.println("║    возвращена в очередь. Следующий браузер запустится    ║");
        System.out.println("║    автоматически.                                        ║");
        System.out.println("╚══════════════════════════════════════════════════════════╝");
        System.out.print("> "); System.out.flush();
    }

    private static String shorten(String s, int max) {
        if (s == null) return "";
        if (s.length() <= max) return s;
        return "…" + s.substring(s.length() - (max - 1));
    }

    private static String padRight(String s, int width) {
        if (s == null) s = "";
        if (s.length() >= width) return s;
        StringBuilder sb = new StringBuilder(s);
        while (sb.length() < width) sb.append(' ');
        return sb.toString();
    }

    // ============================================================
    //  Печать для консоли
    // ============================================================
    public static void printToConsole() {
        ConsoleWriter cw = ConsoleWriter.get();
        cw.ensureNewline();
        System.out.println("[LAUNCHED] total=" + byAccountId.size());
        for (LaunchedEntry e : byAccountId.values()) {
            System.out.println("  " + e.accountId
                    + "  " + e.pluginStatus()
                    + "  sinceLaunch=" + e.msSinceLaunch() + "ms"
                    + (e.msSinceHeartbeat() >= 0
                    ? "  sinceHeartbeat=" + e.msSinceHeartbeat() + "ms"
                    : "  (heartbeat ещё не было)")
                    + (e.pluginEverSeen ? "  [плагин видели]" : ""));
        }
        System.out.print("> "); System.out.flush();
    }
}