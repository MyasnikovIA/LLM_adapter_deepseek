package ru.miacomsoft.rdp.android_server.server.handlers;

import com.sun.net.httpserver.HttpExchange;
import org.json.JSONObject;
import ru.miacomsoft.rdp.android_server.blitz.BlitzAccountManager;
import ru.miacomsoft.rdp.android_server.model.Account;
import ru.miacomsoft.rdp.android_server.server.PluginContext;
import ru.miacomsoft.rdp.android_server.server.PluginEventsHub;
import ru.miacomsoft.rdp.android_server.server.PluginRegistry;
import ru.miacomsoft.rdp.android_server.storage.AccountStorage;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;

/**
 * POST /api/plugin/token-limit
 *
 * Тело: { "tabId": "tab-…", "resetOn": "3h" }
 *
 * Действие:
 *   1) находит аккаунт по tabId → accountId;
 *   2) ставит Account.fullyUsedDate = today и сохраняет accounts.json;
 *   3) broadcast'ит "account-updated" всем вкладкам;
 *   4) уведомляет BlitzAccountManager — если это блиц-аккаунт,
 *      менеджер закроет вкладку и запустит следующий;
 *   5) возвращает { ok, accountId, fullyUsedDate }.
 */
public final class TokenLimitHandler {

    private TokenLimitHandler() {}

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

        String tabId   = req.optString("tabId", "").trim();
        String resetOn = req.optString("resetOn", "");
        if (tabId.isEmpty()) {
            HealthHandler.writeError(ex, 400, "empty 'tabId'"); return;
        }

        PluginRegistry.TabEntry tab = PluginRegistry.get(tabId);
        if (tab == null || tab.accountId == null) {
            HealthHandler.writeError(ex, 404, "tab not registered or no accountId"); return;
        }

        AccountStorage storage = PluginContext.accounts();
        Account target = null;
        for (Account a : storage.getAccounts()) {
            if (a.id != null && a.id.equals(tab.accountId)) { target = a; break; }
        }
        if (target == null) {
            HealthHandler.writeError(ex, 404, "account not found: " + tab.accountId); return;
        }

        String today = LocalDate.now().toString();
        target.fullyUsedDate = today;
        if (target.startedUsedDate == null || target.startedUsedDate.isBlank()) {
            target.startedUsedDate = (target.createdDate != null && !target.createdDate.isBlank())
                    ? target.createdDate : today;
        }

        try {
            storage.save();
        } catch (IOException ioe) {
            HealthHandler.writeError(ex, 500,
                    "save failed: " + ioe.getMessage()); return;
        }

        System.out.println("[PLUGIN] token-limit tab=" + tabId
                + " account=" + tab.accountId
                + " email=" + target.email
                + " fullyUsedDate=" + today
                + (resetOn.isEmpty() ? "" : " (resetOn=" + resetOn + ")"));

        // Сообщить всем вкладкам (включая UI), чтобы обновили состояние
        JSONObject evt = new JSONObject();
        evt.put("type", "account-updated");
        evt.put("accountId", target.id);
        evt.put("fullyUsedDate", today);
        evt.put("reason", "token-limit");
        PluginRegistry.broadcast(evt.toString());

        // НОВОЕ: уведомить менеджер блиц-аккаунтов —
        // если это текущий блиц, он переключится на следующий.
        try {
            BlitzAccountManager.onLimitReached(target.id);
        } catch (Exception e) {
            System.err.println("[BLITZ] onLimitReached failed: " + e.getMessage());
        }

        JSONObject resp = new JSONObject();
        resp.put("ok", true);
        resp.put("accountId", target.id);
        resp.put("fullyUsedDate", today);
        HealthHandler.writeJson(ex, 200, resp);
    }
}