package ru.miacomsoft.rdp.android_server.server;

/**
 * Константы серверной части плагина и второго (Ollama-bridge) сервера.
 */
public final class PluginConstants {

    /** Порт сервера плагина (аккаунты). Переопределяется через -Dplugin.port=... */
    public static int PORT = Integer.getInteger("plugin.port", 11435);

    /**
     * Порт Ollama-совместимого API + bridge для плагина (проект 2, теперь работает
     * внутри проекта 1). Переопределяется через -Dollama.port=...
     */
    public static int OLLAMA_PORT = Integer.getInteger("ollama.port", 11434);

    /** Как долго вкладка считается «живой» после heartbeat. */
    public static final long HEARTBEAT_TTL_MS = 60_000L;

    /** Как часто шлём ": ping" в SSE, чтобы прокси не рвали соединение. */
    public static final long SSE_PING_INTERVAL_MS = 15_000L;

    /** Таймаут ожидания ответа от плагина на команду. */
    public static final long COMMAND_TIMEOUT_MS = 30_000L;

    private PluginConstants() {}

    public static String pluginBaseUrl() {
        return "http://127.0.0.1:" + PORT;
    }

    public static String ollamaBaseUrl() {
        return "http://127.0.0.1:" + OLLAMA_PORT;
    }
}