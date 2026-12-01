package ru.miacomsoft.rdp.android_server.server;

import com.sun.net.httpserver.HttpServer;
import ru.miacomsoft.rdp.android_server.server.handlers.*;

public final class PluginRouter {

    private PluginRouter() {}

    public static void register(HttpServer server) {
        // служебное
        server.createContext("/api/plugin/health",      HealthHandler::handle);

        // от плагина к серверу
        server.createContext("/api/plugin/register",    RegisterHandler::handle);
        server.createContext("/api/plugin/heartbeat",   HeartbeatHandler::handle);
        server.createContext("/api/plugin/status",      StatusHandler::handle);
        server.createContext("/api/plugin/token-limit", TokenLimitHandler::handle);
        server.createContext("/api/plugin/unregister",  UnregisterHandler::handle);
        server.createContext("/api/plugin/mark-used",   MarkUsedHandler::handle);

        // от сервера к плагину (SSE)
        server.createContext("/api/plugin/events",      PluginEventsHub::handle);

        // данные для плагина
        server.createContext("/api/plugin/accounts",    AccountsHandler::handle);
    }
}