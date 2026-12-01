package ru.miacomsoft.rdp.android_server.server.handlers;

import com.sun.net.httpserver.HttpExchange;
import org.json.JSONObject;
import ru.miacomsoft.rdp.android_server.blitz.LaunchedBrowserRegistry;
import ru.miacomsoft.rdp.android_server.server.PluginEventsHub;
import ru.miacomsoft.rdp.android_server.server.PluginRegistry;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * POST /api/plugin/heartbeat
 *
 * Тело (JSON):
 *   {
 *     "tabId":     "tab-…",
 *     "loggedIn":  true|false,
 *     "url":       "https://chat.deepseek.com/…",
 *     "tokenLeft": 12345           // опционально
 *   }
 *
 * Ответ: { "ok": true, "alive": true }
 * Если вкладка не была зарегистрирована — сервер её создаст (lazy-register).
 */
public final class HeartbeatHandler {

    private HeartbeatHandler() {}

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

        PluginRegistry.TabEntry tab = PluginRegistry.get(tabId);
        if (tab == null) {
            // lazy-register: плагин мог стартовать раньше сервера
            tab = PluginRegistry.register(tabId, null, null,
                    req.optString("url", ""), null);
        }
        PluginRegistry.heartbeat(tabId);

        if (req.has("loggedIn")) tab.loggedIn = req.optBoolean("loggedIn");
        if (req.has("url"))      tab.url      = req.optString("url", tab.url);

        // НОВОЕ: продлить lastHeartbeatAt в реестре запусков
        try {
            String accountId = tab.accountId;
            if (accountId != null && !accountId.isBlank()) {
                LaunchedBrowserRegistry.markHeartbeat(accountId);
            }
        } catch (Exception e) {
            System.err.println("[HEARTBEAT] markHeartbeat failed: " + e.getMessage());
        }

        JSONObject resp = new JSONObject();
        resp.put("ok", true);
        resp.put("alive", tab.isAlive());
        HealthHandler.writeJson(ex, 200, resp);
    }
}