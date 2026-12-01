package ru.miacomsoft.rdp.android_server.server.handlers;

import com.sun.net.httpserver.HttpExchange;
import org.json.JSONArray;
import org.json.JSONObject;
import ru.miacomsoft.rdp.android_server.model.Account;
import ru.miacomsoft.rdp.android_server.server.PluginContext;
import ru.miacomsoft.rdp.android_server.server.PluginEventsHub;

import java.io.IOException;

/**
 * GET /api/plugin/accounts?status=all|active|used_up|unused
 *
 * Отдаёт список аккаунтов (без паролей — только метаданные).
 */
public final class AccountsHandler {

    private AccountsHandler() {}

    public static void handle(HttpExchange ex) throws IOException {
        PluginEventsHub.setCors(ex);
        if ("OPTIONS".equalsIgnoreCase(ex.getRequestMethod())) {
            ex.sendResponseHeaders(204, -1); ex.close(); return;
        }
        if (!"GET".equalsIgnoreCase(ex.getRequestMethod())) {
            HealthHandler.writeError(ex, 405, "method not allowed"); return;
        }

        String status = PluginEventsHub.queryParam(ex.getRequestURI().getQuery(), "status");
        if (status == null || status.isBlank()) status = "all";

        JSONArray arr = new JSONArray();
        for (Account a : PluginContext.accounts().getAccounts()) {
            if ("active".equals(status)  && !"active".equals(a.status()))  continue;
            if ("used_up".equals(status) && !"used_up".equals(a.status())) continue;
            if ("unused".equals(status)  && !"unused".equals(a.status()))  continue;

            JSONObject o = new JSONObject();
            o.put("id",             a.id);
            o.put("name",           a.name == null ? "" : a.name);
            o.put("email",          a.email == null ? "" : a.email);
            o.put("channel",        a.channel == null ? JSONObject.NULL : a.channel);
            o.put("comment",        a.comment == null ? "" : a.comment);
            o.put("hidden",         a.hidden);
            o.put("status",         a.status());
            o.put("statusLabel",    a.statusLabel());
            o.put("createdDate",    a.createdDate == null ? JSONObject.NULL : a.createdDate);
            o.put("startedUsedDate",a.startedUsedDate == null ? JSONObject.NULL : a.startedUsedDate);
            o.put("fullyUsedDate",  a.fullyUsedDate == null ? JSONObject.NULL : a.fullyUsedDate);
            o.put("lastUsed",       a.lastUsed == null ? JSONObject.NULL : a.lastUsed);
            o.put("profileDir",     a.profileDir == null ? "" : a.profileDir);
            arr.put(o);
        }

        JSONObject resp = new JSONObject();
        resp.put("ok", true);
        resp.put("count", arr.length());
        resp.put("filter", status);
        resp.put("accounts", arr);
        HealthHandler.writeJson(ex, 200, resp);
    }
}