package ru.miacomsoft.rdp.android_server.server.handlers;

import com.sun.net.httpserver.HttpExchange;
import org.json.JSONObject;
import ru.miacomsoft.rdp.android_server.blitz.BlitzAccountManager;
import ru.miacomsoft.rdp.android_server.blitz.LaunchedBrowserRegistry;
import ru.miacomsoft.rdp.android_server.server.PluginEventsHub;
import ru.miacomsoft.rdp.android_server.server.PluginRegistry;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * POST /api/plugin/unregister
 *
 * Тело: { "tabId": "tab-…", "reason": "pagehide" | "logout" | "…" }
 */
public final class UnregisterHandler {

    private UnregisterHandler() {}

    public static void handle(HttpExchange ex) throws IOException {
        PluginEventsHub.setCors(ex);
        if ("OPTIONS".equalsIgnoreCase(ex.getRequestMethod())) {
            ex.sendResponseHeaders(204, -1); ex.close(); return;
        }
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            HealthHandler.writeError(ex, 405, "method not allowed"); return;
        }

        String raw;
        try (InputStream is = ex.getRequestBody()) {
            raw = new String(is.readAllBytes(), StandardCharsets.UTF_8);
        }

        JSONObject req;
        try { req = new JSONObject(raw); }
        catch (Exception e) {
            HealthHandler.writeError(ex, 400, "invalid json"); return;
        }

        String tabId = req.optString("tabId", "").trim();
        if (tabId.isEmpty()) {
            HealthHandler.writeError(ex, 400, "empty 'tabId'"); return;
        }
        String reason = req.optString("reason", "");

        System.out.println("[PLUGIN] unregister tab=" + tabId
                + (reason.isEmpty() ? "" : " (" + reason + ")"));

        // ВАЖНО: сохраняем accountId ДО удаления из PluginRegistry,
        // иначе потом findByAccountId/get(tabId) вернёт null и ротация
        // блиц-аккаунтов не сработает.
        PluginRegistry.TabEntry tab = PluginRegistry.get(tabId);
        String accountId = (tab != null) ? tab.accountId : null;

        PluginRegistry.unregister(tabId);

        // Помечаем запуск как закрытый в реестре (grid перестаёт его видеть)
        try {
            if (accountId != null) {
                LaunchedBrowserRegistry.markClosed(accountId);
            }
        } catch (Exception e) {
            System.err.println("[UNREGISTER] markClosed failed: " + e.getMessage());
        }

        // ИСПРАВЛЕНО: передаём accountId, а не tabId —
        // BlitzAccountManager.onTabClosed теперь принимает accountId.
        try {
            if (accountId != null) {
                BlitzAccountManager.onTabClosed(accountId);
            }
        } catch (Exception e) {
            System.err.println("[UNREGISTER] blitz.onTabClosed failed: " + e.getMessage());
        }

        JSONObject resp = new JSONObject();
        resp.put("ok", true);
        resp.put("tabId", tabId);
        HealthHandler.writeJson(ex, 200, resp);
    }
}