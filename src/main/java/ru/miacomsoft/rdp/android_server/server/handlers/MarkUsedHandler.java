package ru.miacomsoft.rdp.android_server.server.handlers;

import com.sun.net.httpserver.HttpExchange;
import org.json.JSONObject;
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
 * POST /api/plugin/mark-used
 *
 * Тело:
 *   { "accountId": "…",
 *     "fullyUsed":   true|false,   // true → полностью использован (сегодня)
 *     "startedUsed": true|false }  // true → начал использоваться (сегодня)
 *
 *   Или для «снять метку»:
 *   { "accountId": "…", "fullyUsed": false, "clearFullyUsed": true }
 *
 * Ответ: { ok, accountId, fullyUsedDate, startedUsedDate }
 */
public final class MarkUsedHandler {

    private MarkUsedHandler() {}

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

        String accountId = req.optString("accountId", "").trim();
        if (accountId.isEmpty()) {
            HealthHandler.writeError(ex, 400, "empty 'accountId'"); return;
        }

        AccountStorage storage = PluginContext.accounts();
        Account target = null;
        for (Account a : storage.getAccounts()) {
            if (a.id != null && a.id.equals(accountId)) { target = a; break; }
        }
        if (target == null) {
            HealthHandler.writeError(ex, 404, "account not found: " + accountId); return;
        }

        String today = LocalDate.now().toString();

        if (req.optBoolean("clearFullyUsed", false)) {
            target.fullyUsedDate = null;
        } else if (req.optBoolean("fullyUsed", false)) {
            target.fullyUsedDate = today;
        }
        if (req.optBoolean("startedUsed", false)
                && (target.startedUsedDate == null || target.startedUsedDate.isBlank())) {
            target.startedUsedDate = (target.createdDate != null && !target.createdDate.isBlank())
                    ? target.createdDate : today;
        }

        try {
            storage.save();
        } catch (IOException ioe) {
            HealthHandler.writeError(ex, 500, "save failed: " + ioe.getMessage()); return;
        }

        System.out.println("[PLUGIN] mark-used account=" + accountId
                + " fully=" + (target.fullyUsedDate == null ? "-" : target.fullyUsedDate)
                + " started=" + (target.startedUsedDate == null ? "-" : target.startedUsedDate));

        JSONObject evt = new JSONObject();
        evt.put("type", "account-updated");
        evt.put("accountId", accountId);
        evt.put("fullyUsedDate", target.fullyUsedDate == null
                ? JSONObject.NULL : target.fullyUsedDate);
        evt.put("startedUsedDate", target.startedUsedDate == null
                ? JSONObject.NULL : target.startedUsedDate);
        evt.put("reason", "mark-used");
        PluginRegistry.broadcast(evt.toString());

        JSONObject resp = new JSONObject();
        resp.put("ok", true);
        resp.put("accountId", accountId);
        resp.put("fullyUsedDate",   target.fullyUsedDate   == null ? JSONObject.NULL : target.fullyUsedDate);
        resp.put("startedUsedDate", target.startedUsedDate == null ? JSONObject.NULL : target.startedUsedDate);
        HealthHandler.writeJson(ex, 200, resp);
    }
}