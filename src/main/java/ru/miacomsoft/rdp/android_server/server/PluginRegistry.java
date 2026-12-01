package ru.miacomsoft.rdp.android_server.server;

import ru.miacomsoft.rdp.android_server.blitz.BlitzAccountManager;
import ru.miacomsoft.rdp.android_server.blitz.LaunchedBrowserRegistry;

import java.util.*;
import java.util.concurrent.*;

/**
 * Реестр подключённых вкладок плагина + очередь исходящих команд.
 *
 * Одна вкладка = один tabId (UUID из плагина) + accountId (UUID из accounts.json).
 * Вкладка живёт, пока не истечёт heartbeat (см. PluginConstants.HEARTBEAT_TTL_MS).
 */
public final class PluginRegistry {

    public static final class TabEntry {
        public final String tabId;
        public volatile String accountId;
        public volatile String email;
        public volatile String url;
        public volatile String userAgent;
        public volatile boolean loggedIn;
        public volatile long lastSeenAt = System.currentTimeMillis();
        public final BlockingQueue<String> outbound = new LinkedBlockingQueue<>();

        TabEntry(String tabId) { this.tabId = tabId; }

        public boolean isAlive() {
            return System.currentTimeMillis() - lastSeenAt < PluginConstants.HEARTBEAT_TTL_MS;
        }
    }

    private static final Map<String, TabEntry> tabsById    = new ConcurrentHashMap<>();
    private static final Map<String, String>   tabByAccId = new ConcurrentHashMap<>();

    private PluginRegistry() {}

    // ---------- регистрация ----------

    public static TabEntry register(String tabId, String accountId, String email,
                                    String url, String userAgent) {
        TabEntry t = tabsById.computeIfAbsent(tabId, TabEntry::new);
        t.accountId = accountId;
        t.email     = email;
        t.url       = url;
        t.userAgent = userAgent;
        t.lastSeenAt = System.currentTimeMillis();
        if (accountId != null && !accountId.isBlank()) {
            tabByAccId.put(accountId, tabId);
        }
        return t;
    }

    public static void heartbeat(String tabId) {
        TabEntry t = tabsById.get(tabId);
        if (t != null) t.lastSeenAt = System.currentTimeMillis();
    }

    public static TabEntry get(String tabId) {
        return tabId == null ? null : tabsById.get(tabId);
    }

    public static void unregister(String tabId) {
        TabEntry t = tabsById.remove(tabId);
        if (t != null && t.accountId != null) tabByAccId.remove(t.accountId);
    }

    // ---------- готовность вкладки ----------
    /**
     * Есть ли хотя бы одна ЖИВАЯ вкладка с зарегистрированным плагином,
     * готовая принять запрос (т.е. с loggedIn=true).
     *
     * Используется BlitzAccountManager.ensureStarted(), чтобы не открывать
     * новое окно, когда уже есть кому обслужить запрос.
     */
    public static boolean hasReadyTab() {
        for (TabEntry t : tabsById.values()) {
            if (t.isAlive() && t.loggedIn) return true;
        }
        return false;
    }

    /**
     * Периодическая чистка мёртвых вкладок (вызывается из watchdog).
     *
     * ВАЖНО (см. задачу): purgeDead больше НЕ запускает следующий браузер
     * через BlitzAccountManager.onTabClosed(...). Вместо этого вызываются
     * «deferred»-версии, которые только помечают аккаунт пропущенным.
     *
     * Следующий браузер запустится «по требованию» из ensureStarted()
     * при следующем запросе в LLM (когда нет живых вкладок).
     */
    public static void purgeDead() {
        List<String> dead = new ArrayList<>();
        for (Map.Entry<String, TabEntry> e : tabsById.entrySet()) {
            if (!e.getValue().isAlive()) dead.add(e.getKey());
        }
        for (String tabId : dead) {
            TabEntry t = tabsById.get(tabId);
            String accountId = (t != null) ? t.accountId : null;

            unregister(tabId);

            try {
                if (accountId != null) {
                    LaunchedBrowserRegistry.markClosed(accountId);
                }
            } catch (Exception ex) {
                System.err.println("[REGISTRY] markClosed failed: " + ex.getMessage());
            }

            try {
                if (accountId != null) {
                    // DEFERRED: только помечаем, без немедленного запуска
                    BlitzAccountManager.onTabClosedDeferred(accountId);
                }
            } catch (Exception ex) {
                System.err.println("[REGISTRY] blitz.onTabClosedDeferred failed: "
                        + ex.getMessage());
            }
        }
    }

    // ---------- выбор вкладки ----------

    public static List<TabEntry> snapshot() {
        return new ArrayList<>(tabsById.values());
    }

    public static TabEntry findByAccountId(String accountId) {
        String tabId = tabByAccId.get(accountId);
        return tabId == null ? null : tabsById.get(tabId);
    }

    public static TabEntry pickAnyAlive() {
        for (TabEntry t : tabsById.values()) if (t.isAlive()) return t;
        return null;
    }

    // ---------- исходящие команды ----------

    public static boolean send(String tabId, String json) {
        TabEntry t = tabsById.get(tabId);
        if (t == null) return false;
        t.outbound.offer(json);
        return true;
    }

    public static void broadcast(String json) {
        for (TabEntry t : tabsById.values()) {
            if (t.isAlive()) t.outbound.offer(json);
        }
    }
}