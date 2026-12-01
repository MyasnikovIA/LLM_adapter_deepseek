package ru.miacomsoft.rdp.android_server;

import com.formdev.flatlaf.FlatLightLaf;
import com.sun.net.httpserver.HttpServer;
import ru.miacomsoft.rdp.android_server.blitz.BlitzAccountManager;
import ru.miacomsoft.rdp.android_server.blitz.LaunchedBrowserRegistry;
import ru.miacomsoft.rdp.android_server.bridge.BridgeCommands;
import ru.miacomsoft.rdp.android_server.bridge.BridgeConstants;
import ru.miacomsoft.rdp.android_server.bridge.BridgeRouter;
import ru.miacomsoft.rdp.android_server.bridge.ConsoleWriter;
import ru.miacomsoft.rdp.android_server.config.Config;
import ru.miacomsoft.rdp.android_server.ollama.OllamaConstants;
import ru.miacomsoft.rdp.android_server.ollama.OllamaRouter;
import ru.miacomsoft.rdp.android_server.server.PluginConstants;
import ru.miacomsoft.rdp.android_server.server.PluginContext;
import ru.miacomsoft.rdp.android_server.server.PluginRegistry;
import ru.miacomsoft.rdp.android_server.server.PluginRouter;
import ru.miacomsoft.rdp.android_server.storage.AccountStorage;
import ru.miacomsoft.rdp.android_server.storage.ChannelStorage;
import ru.miacomsoft.rdp.android_server.ui.MainFrame;

import javax.swing.*;
import java.io.File;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URISyntaxException;
import java.nio.file.*;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

public class Main {

    private static final String DATA_DIR_NAME = "data";

    public static void main(String[] args) {
        try { UIManager.setLookAndFeel(new FlatLightLaf()); }
        catch (Exception ignored) { }

        Path dataDir = locateDataDir();
        Path accountsFile = dataDir.resolve("accounts.json");
        Path channelsFile = dataDir.resolve("channels.json");
        Path configFile   = dataDir.resolve("config.json");

        System.out.println("[Main] data directory : " + dataDir);
        System.out.println("[Main] accounts.json  : " + accountsFile);
        System.out.println("[Main] channels.json  : " + channelsFile);
        System.out.println("[Main] config.json    : " + configFile);

        try {
            Config.load(configFile.toFile());
        } catch (org.json.JSONException e) {
            System.err.println("[CONFIG] JSON parse failed. Exiting.");
            System.exit(1);
            return;
        } catch (IOException e) {
            System.err.println("[CONFIG] read failed: " + e.getMessage()
                    + " — using defaults.");
        }
        BridgeConstants.applyFromConfig();
        OllamaConstants.applyFromConfig();
        ConsoleWriter.get().reconfigure();

        AccountStorage accountStorage = new AccountStorage(accountsFile);
        ChannelStorage channelStorage = new ChannelStorage(channelsFile);

        try {
            accountStorage.load();
            channelStorage.load();
        } catch (IOException e) {
            JOptionPane.showMessageDialog(null,
                    "Не удалось прочитать данные из:\n" + dataDir
                            + "\n\n" + e.getMessage(),
                    "Ошибка", JOptionPane.ERROR_MESSAGE);
            System.exit(1);
        }

        // ============================================================
        //  СЕРВЕР 1: плагин-аккаунты (11435)
        // ============================================================
        PluginContext.init(accountStorage, channelStorage);

        try {
            HttpServer pluginServer = HttpServer.create(
                    new InetSocketAddress(PluginConstants.PORT), 0);
            pluginServer.setExecutor(Executors.newCachedThreadPool());
            PluginRouter.register(pluginServer);
            pluginServer.start();

            System.out.println("[PLUGIN] listening on "
                    + PluginConstants.pluginBaseUrl() + "/api/plugin/health");
        } catch (IOException ioe) {
            System.err.println("[PLUGIN] cannot start on port "
                    + PluginConstants.PORT + ": " + ioe.getMessage());
            JOptionPane.showMessageDialog(null,
                    "Не удалось запустить plugin-сервер на порту "
                            + PluginConstants.PORT + ":\n" + ioe.getMessage()
                            + "\n\nЗадайте другой порт через -Dplugin.port=NNNN",
                    "Ошибка", JOptionPane.ERROR_MESSAGE);
        }

        // ============================================================
        //  СЕРВЕР 2: Ollama API + bridge (11434)
        // ============================================================
        try {
            HttpServer ollamaServer = HttpServer.create(
                    new InetSocketAddress(PluginConstants.OLLAMA_PORT), 0);
            ollamaServer.setExecutor(Executors.newCachedThreadPool());
            BridgeRouter.register(ollamaServer);
            OllamaRouter.register(ollamaServer);
            ollamaServer.start();

            System.out.println("[OLLAMA] listening on "
                    + PluginConstants.ollamaBaseUrl() + "/api/tags");
            System.out.println("[OLLAMA] bridge SSE : "
                    + PluginConstants.ollamaBaseUrl() + "/events?tabId=...");
            System.out.println("[OLLAMA] bridge log : "
                    + PluginConstants.ollamaBaseUrl() + "/log");
        } catch (IOException ioe) {
            System.err.println("[OLLAMA] cannot start on port "
                    + PluginConstants.OLLAMA_PORT + ": " + ioe.getMessage());
            JOptionPane.showMessageDialog(null,
                    "Не удалось запустить Ollama-сервер на порту "
                            + PluginConstants.OLLAMA_PORT + ":\n" + ioe.getMessage()
                            + "\n\nЗадайте другой порт через -Dollama.port=NNNN",
                    "Ошибка", JOptionPane.ERROR_MESSAGE);
        }

        // ============================================================
        //  BLITZ: режим готов, но первый браузер запустится
        //         ТОЛЬКО при первом запросе к Ollama API
        // ============================================================
        System.out.println("[BLITZ] режим блиц готов. "
                + "Первый запрос к Ollama (/api/chat, /api/generate, "
                + "/v1/chat/completions, /v1/completions) запустит "
                + "первый аккаунт из списка «Исчерпан (блиц)».");
        System.out.println("[BLITZ] команды: blitzStart, blitzNext, "
                + "blitzStatus, blitzList, blitzStop, launchedList");

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            try {
                System.out.println("[Main] shutdown → blitz.stop()");
                BlitzAccountManager.stop();
            } catch (Exception ignored) {}
        }, "blitz-shutdown"));

        // ============================================================
        //  Watchdog'и
        // ============================================================
        ScheduledExecutorService sched =
                Executors.newScheduledThreadPool(3);
        // чистка мёртвых вкладок плагина
        sched.scheduleAtFixedRate(PluginRegistry::purgeDead, 30, 30, TimeUnit.SECONDS);
        // watchdog стрима Ollama-bridge
        sched.scheduleAtFixedRate(BridgeCommands::watchdogTick, 10, 10, TimeUnit.SECONDS);
        // НОВОЕ: watchdog запущенных браузеров (плагин не подключился → пропустить)
        sched.scheduleAtFixedRate(LaunchedBrowserRegistry::tick, 10, 10, TimeUnit.SECONDS);

        // ============================================================
        //  UI
        // ============================================================
        SwingUtilities.invokeLater(() -> {
            MainFrame f = new MainFrame(accountStorage, channelStorage);
            f.setVisible(true);
        });
    }

    // ---------- Поиск каталога data ----------

    private static Path locateDataDir() {
        String explicit = System.getProperty("app.data");
        if (explicit != null && !explicit.isBlank()) {
            Path p = Paths.get(explicit).toAbsolutePath().normalize();
            ensureDir(p);
            return p;
        }

        List<Path> candidates = new ArrayList<>();

        Path jarDir = jarDirectory();
        if (jarDir != null) {
            candidates.add(jarDir.resolve(DATA_DIR_NAME));
            Path parent = jarDir.getParent();
            if (parent != null) candidates.add(parent.resolve(DATA_DIR_NAME));
        }

        Path cwd = Paths.get("").toAbsolutePath().normalize();
        candidates.add(cwd.resolve(DATA_DIR_NAME));

        Path up = cwd;
        for (int i = 0; i < 5 && up != null; i++) {
            candidates.add(up.resolve(DATA_DIR_NAME));
            up = up.getParent();
        }

        Path home = Paths.get(System.getProperty("user.home", "."));
        candidates.add(home.resolve("LLM_adapter_deepseek").resolve(DATA_DIR_NAME));

        for (Path c : candidates) {
            if (Files.isDirectory(c)) return c;
        }

        Path target;
        if (jarDir != null) target = jarDir.resolve(DATA_DIR_NAME);
        else                target = cwd.resolve(DATA_DIR_NAME);
        ensureDir(target);
        System.out.println("[Main] data directory не найден, создан новый: " + target);
        return target;
    }

    private static Path jarDirectory() {
        try {
            Path self = Paths.get(Main.class.getProtectionDomain()
                    .getCodeSource().getLocation().toURI());
            if (Files.isRegularFile(self)) return self.getParent();
            Path p = self;
            if (p.getFileName() != null && "classes".equals(p.getFileName().toString())) {
                Path target = p.getParent();
                if (target != null && target.getParent() != null) return target.getParent();
                return target;
            }
            return p;
        } catch (URISyntaxException | SecurityException e) {
            return null;
        }
    }

    private static void ensureDir(Path p) {
        try { Files.createDirectories(p); }
        catch (IOException e) {
            System.err.println("[Main] Не удалось создать каталог: " + p
                    + " (" + e.getMessage() + ")");
        }
    }
}