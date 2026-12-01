package ru.miacomsoft.rdp.android_server.blitz;

import org.json.JSONArray;
import org.json.JSONObject;
import ru.miacomsoft.rdp.android_server.bridge.BridgeCommands;
import ru.miacomsoft.rdp.android_server.bridge.ConsoleWriter;
import ru.miacomsoft.rdp.android_server.bridge.TabRegistry;
import ru.miacomsoft.rdp.android_server.model.Account;
import ru.miacomsoft.rdp.android_server.server.PluginContext;
import ru.miacomsoft.rdp.android_server.server.PluginRegistry;
import ru.miacomsoft.rdp.android_server.service.BrowserLauncher;
import ru.miacomsoft.rdp.android_server.storage.AccountStorage;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Менеджер блиц-аккаунтов.
 *
 * ПРИНЦИПИАЛЬНОЕ ИЗМЕНЕНИЕ (см. задачу):
 *   Браузер запускается ТОЛЬКО «по требованию» — в момент, когда:
 *     • пришёл запрос в LLM (chat/generate/v1-chat/v1-completions),
 *     • НЕТ ни одной живой вкладки, готовой принять запрос.
 *
 *   Если запроса нет — никакой автоматический запуск не происходит:
 *     • watchdog (LaunchedBrowserRegistry.tick) только ПОМЕЧАЕТ вкладку
 *       как мёртвую через onTabClosedDeferred/onPluginMissingDeferred,
 *       но НЕ запускает следующую.
 *     • следующий запуск произойдёт из ensureStarted() при следующем запросе.
 *
 * Защита от гонок:
 *   Флаг launching гарантирует, что при пачке параллельных запросов будет
 *   запущено максимум одно окно.
 */
public final class BlitzAccountManager {

    private static final Set<String> usedThisSession = new LinkedHashSet<>();
    private static final List<Account> pendingBlitz   = new ArrayList<>();
    private static final List<Account> pendingRegular = new ArrayList<>();

    private static volatile Account current           = null;
    private static volatile long    currentLaunchedAt = 0L;
    private static volatile boolean stopped           = false;
    private static volatile boolean transitioning     = false;

    /** Защита от параллельного запуска нескольких окон при пачке запросов. */
    private static volatile boolean launching         = false;

    private static final long PLUGIN_GRACE_MS = 60_000L;

    private BlitzAccountManager() {}

    // ============================================================
    //  «По требованию»: вызывается из Ollama-эндпоинтов
    // ============================================================
    /**
     * Вызывается на КАЖДЫЙ запрос к LLM (chat/generate/v1-*).
     *
     * Логика:
     *   1) если текущая вкладка жива — ничего не делаем;
     *   2) если есть хоть одна готовая вкладка (PluginRegistry/TabRegistry)
     *      — ничего не делаем (вкладка сама обслужит запрос);
     *   3) если уже идёт запуск — второй запрос не плодит окна;
     *   4) иначе: помечаем текущий как использованный (если он мёртв)
     *      и запускаем следующий аккаунт.
     */
    public static synchronized void ensureStarted() {
        if (stopped) return;

        System.out.println("[BLITZ] ensureStarted: current="
                + (current == null ? "null" : current.email)
                + ", alive=" + (current != null && isCurrentAlive()));

        // 1) Уже есть живая вкладка текущего аккаунта — ничего не запускаем.
        if (current != null && isCurrentAlive()) {
            return;
        }

        // 2) Есть другая живая вкладка (из другого источника) — тоже не запускаем.
        if (hasAnyReadyTab()) {
            System.out.println("[BLITZ] есть готовая вкладка — запуск не требуется");
            return;
        }

        // 3) Запуск уже идёт — не плодим окна.
        if (launching) {
            System.out.println("[BLITZ] запуск уже идёт — ждём существующую вкладку");
            return;
        }

        // 4) Текущий аккаунт есть, но вкладка мертва — ротация.
        if (current != null) {
            System.out.println("[BLITZ] текущая вкладка не отвечает — ротация");
            markUsedThisSession(current);
            current = null;
        }

        // 5) Запускаем следующий аккаунт «по требованию».
        launching = true;
        try {
            launchNext();
        } finally {
            launching = false;
        }
    }

    /** Есть ли хоть одна живая вкладка, готовая принять запрос. */
    private static boolean hasAnyReadyTab() {
        try {
            if (PluginRegistry.hasReadyTab()) return true;
        } catch (Exception ignored) {}
        try {
            if (TabRegistry.hasReadyTab()) return true;
        } catch (Exception ignored) {}
        return false;
    }

    // ============================================================
    //  Ручные команды (кнопки UI / stdin): запускают немедленно
    // ============================================================
    public static synchronized void start() {
        stopped = false;
        if (current != null && isCurrentAlive()) {
            System.out.println("[BLITZ] уже запущен: " + current);
            return;
        }
        ensureStarted();
    }

    public static synchronized void next() {
        System.out.println("[BLITZ] ручной переход → следующий");
        Account old = current;
        current = null;
        if (old != null) {
            transitioning = true;
            try { closeCurrentTab(old); }
            finally { transitioning = false; }
        }
        if (launching) return; // защита от параллельного запуска
        launching = true;
        try { launchNext(); }
        finally { launching = false; }
    }

    public static synchronized void stop() {
        stopped = true;
        System.out.println("[BLITZ] остановлен пользователем");
        Account old = current;
        current = null;
        if (old != null) {
            transitioning = true;
            try { closeCurrentTab(old); }
            finally { transitioning = false; }
        }
        pendingBlitz.clear();
        pendingRegular.clear();
    }

    // ============================================================
    //  «Жёсткие» обработчики: вызываются, когда нужен НЕМЕДЛЕННЫЙ
    //  переход (например, явный token-limit во время активного запроса).
    // ============================================================
    public static synchronized void onLimitReached(String accountId) {
        if (stopped) return;

        if (current == null) {
            System.out.println("[BLITZ] лимит исчерпан, но current=null — запускаем следующий");
            if (!launching) {
                launching = true;
                try { launchNext(); } finally { launching = false; }
            }
            return;
        }

        if (accountId != null && !accountId.equals(current.id)) {
            return;
        }

        Account old = current;
        System.out.println("[BLITZ] лимит исчерпан: " + old + " — переход к следующему");
        markUsedThisSession(old);
        current = null;

        transitioning = true;
        try { closeCurrentTab(old); }
        finally { transitioning = false; }

        if (!launching) {
            launching = true;
            try { launchNext(); } finally { launching = false; }
        }
    }

    /** Жёсткий: пользователь закрыл вкладку во время активного запроса. */
    public static synchronized void onTabClosed(String accountId) {
        if (transitioning) return;
        if (accountId == null) return;
        if (current == null) return;
        if (!accountId.equals(current.id)) return;

        Account old = current;
        System.out.println("[BLITZ] вкладка закрыта пользователем: " + old);
        markUsedThisSession(old);
        current = null;

        if (!launching) {
            launching = true;
            try { launchNext(); } finally { launching = false; }
        }
    }

    /** Жёсткий: плагин так и не подключился к запущенной вкладке. */
    public static synchronized void onPluginMissing(String accountId) {
        if (accountId == null) return;
        System.out.println("[BLITZ] плагин не подключился: account=" + accountId);

        if (current == null || !accountId.equals(current.id)) return;

        Account old = current;
        markUsedThisSession(old);
        current = null;
        transitioning = true;
        try { closeCurrentTab(old); }
        finally { transitioning = false; }

        if (!launching) {
            launching = true;
            try { launchNext(); } finally { launching = false; }
        }
    }

    // ============================================================
    //  «Мягкие» обработчики: только помечают, БЕЗ немедленного запуска.
    //  Используются watchdog'ом LaunchedBrowserRegistry.tick(),
    //  чтобы не открывать окно, когда нет активного запроса к LLM.
    // ============================================================
    /**
     * Мягкая версия onTabClosed: пометить аккаунт как использованный и
     * сбросить current, но НЕ запускать следующий.
     *
     * Следующий аккаунт запустится при следующем запросе через ensureStarted().
     */
    public static synchronized void onTabClosedDeferred(String accountId) {
        if (transitioning) return;
        if (accountId == null) return;
        if (current == null) return;
        if (!accountId.equals(current.id)) return;

        Account old = current;
        System.out.println("[BLITZ] (deferred) вкладка потеряна: " + old
                + " — следующий запуск по запросу");
        markUsedThisSession(old);
        current = null;
    }

    /**
     * Мягкая версия onPluginMissing: пометить, но НЕ запускать следующий.
     */
    public static synchronized void onPluginMissingDeferred(String accountId) {
        if (accountId == null) return;
        if (current == null || !accountId.equals(current.id)) return;

        Account old = current;
        System.out.println("[BLITZ] (deferred) плагин не подключился: " + old
                + " — следующий запуск по запросу");
        markUsedThisSession(old);
        current = null;
    }

    // ============================================================
    //  Очередь и запуск
    // ============================================================
    private static void buildQueue() {
        pendingBlitz.clear();
        pendingRegular.clear();

        AccountStorage storage = PluginContext.accounts();
        for (Account a : storage.getAccounts()) {
            if (a.id == null) continue;
            if (usedThisSession.contains(a.id)) continue;

            if ("used_up".equals(a.status())) {
                pendingBlitz.add(a);
            } else {
                pendingRegular.add(a);
            }
        }
        System.out.println("[BLITZ] очередь построена: блиц=" + pendingBlitz.size()
                + ", обычных=" + pendingRegular.size());
    }

    private static void markUsedThisSession(Account a) {
        if (a != null && a.id != null) usedThisSession.add(a.id);
    }

    private static Account pollFromQueue(List<Account> queue) {
        while (!queue.isEmpty()) {
            Account a = queue.remove(0);
            if (usedThisSession.contains(a.id)) continue;
            return a;
        }
        return null;
    }

    private static void launchNext() {
        if (stopped) return;

        Account next = pollFromQueue(pendingBlitz);
        if (next == null) next = pollFromQueue(pendingRegular);

        if (next == null) {
            buildQueue();
            next = pollFromQueue(pendingBlitz);
            if (next == null) next = pollFromQueue(pendingRegular);
        }

        if (next == null) {
            printAllExhausted();
            return;
        }

        launchAccount(next);
    }

    private static void launchAccount(Account acc) {
        current = acc;
        currentLaunchedAt = System.currentTimeMillis();

        String source = "used_up".equals(acc.status()) ? "БЛИЦ" : "ОБЫЧНЫЙ";
        System.out.println("[BLITZ] launchAccount (" + source + "): " + acc
                + " (id=" + acc.id + ", status=" + acc.status() + ")");

        try {
            BrowserLauncher.launchForSetup(acc);
            System.out.println("[BLITZ] ✅ BrowserLauncher.launchForSetup выполнен");
        } catch (IOException e) {
            System.err.println("[BLITZ] ❌ не удалось запустить браузер: "
                    + e.getMessage() + " — пропускаем");
            markUsedThisSession(acc);
            current = null;
            launchNext();
        }
    }

    private static void closeCurrentTab(Account acc) {
        if (acc == null || acc.id == null) return;
        PluginRegistry.TabEntry tab = PluginRegistry.findByAccountId(acc.id);
        if (tab == null) return;
        try {
            JSONObject cmd = new JSONObject();
            cmd.put("type", "closeTab");
            cmd.put("tabId", tab.tabId);
            BridgeCommands.sendFireAndForget(cmd.toString(), null);
        } catch (Exception ignored) {}
    }

    private static boolean isCurrentAlive() {
        if (current == null || current.id == null) return false;

        LaunchedBrowserRegistry.LaunchedEntry e = LaunchedBrowserRegistry.get(current.id);
        if (e != null) {
            if (e.isAlive()) {
                if (e.isPluginPresent() && !e.isPluginStale()) {
                    return true; // Плагин работает
                }
                if (e.msSinceLaunch() < PLUGIN_GRACE_MS) {
                    return true; // Только запущен, ждем плагин
                }
            }
            return false;
        }

        PluginRegistry.TabEntry tab = PluginRegistry.findByAccountId(current.id);
        if (tab != null && tab.isAlive()) return true;

        return false;
    }

    private static void printAllExhausted() {
        ConsoleWriter cw = ConsoleWriter.get();
        cw.ensureNewline();
        System.out.println();
        System.out.println("╔══════════════════════════════════════════════════════════╗");
        System.out.println("║  ВСЕ АККАУНТЫ ИСЧЕРПАНЫ (в этой сессии)                  ║");
        System.out.println("╠══════════════════════════════════════════════════════════╣");
        System.out.println("║  • Блиц-аккаунтов для попытки — нет                      ║");
        System.out.println("║  • Обычных аккаунтов — нет                               ║");
        System.out.println("║                                                          ║");
        System.out.println("║  Что делать:                                             ║");
        System.out.println("║   1. Добавьте новые аккаунты через UI (кнопка «Добавить»)║");
        System.out.println("║   2. Или нажмите «Снять метку 'исчерпан'» на нужном      ║");
        System.out.println("║      аккаунте, если считаете что лимит уже сброшен       ║");
        System.out.println("║   3. Следующий запрос к Ollama автоматически подхватит   ║");
        System.out.println("║      новые записи                                        ║");
        System.out.println("╚══════════════════════════════════════════════════════════╝");
        System.out.print("> "); System.out.flush();
    }

    public static String statusLine() {
        return "[BLITZ] stopped=" + stopped
                + " current=" + (current == null ? "-" : current.email)
                + " blitz=" + pendingBlitz.size()
                + " regular=" + pendingRegular.size()
                + " used=" + usedThisSession.size()
                + " launching=" + launching;
    }

    public static void printStatusToConsole() {
        ConsoleWriter cw = ConsoleWriter.get();
        cw.ensureNewline();
        System.out.println(statusLine());
        System.out.print("> "); System.out.flush();
    }

    public static JSONObject statusJson() {
        JSONObject o = new JSONObject();
        o.put("stopped", stopped);
        o.put("launching", launching);
        o.put("currentId",    current == null ? JSONObject.NULL : current.id);
        o.put("currentEmail", current == null ? JSONObject.NULL : current.email);
        o.put("blitzCount",   pendingBlitz.size());
        o.put("regularCount", pendingRegular.size());

        JSONArray bArr = new JSONArray();
        for (Account a : pendingBlitz) {
            JSONObject e = new JSONObject();
            e.put("id", a.id); e.put("email", a.email); e.put("name", a.name);
            bArr.put(e);
        }
        o.put("pendingBlitz", bArr);

        JSONArray rArr = new JSONArray();
        for (Account a : pendingRegular) {
            JSONObject e = new JSONObject();
            e.put("id", a.id); e.put("email", a.email); e.put("name", a.name);
            rArr.put(e);
        }
        o.put("pendingRegular", rArr);
        o.put("usedThisSession", new JSONArray(usedThisSession));
        return o;
    }

    public static List<Account> pendingList() {
        List<Account> all = new ArrayList<>();
        all.addAll(pendingBlitz);
        all.addAll(pendingRegular);
        return all;
    }

    public static Account current() {
        return current;
    }
}