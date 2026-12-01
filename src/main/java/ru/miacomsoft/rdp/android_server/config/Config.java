package ru.miacomsoft.rdp.android_server.config;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;


import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Загрузчик config.json.
 *
 * Поведение:
 *   1) Если файла нет — создаётся шаблон с комментариями по указанному
 *      пути (создаются и родительские каталоги), затем грузится.
 *   2) Если файл пустой — перезаписывается шаблоном.
 *   3) Перед парсингом из текста удаляются комментарии
 *      (// до конца строки и / * ... * /), при этом содержимое строковых
 *      литералов ("...") не затрагивается.
 *   4) chromePathWindows / chromePathLinux — путь к браузеру.
 *      Пусто (""/null) — авто-поиск Chrome, иначе системный браузер.
 *   5) browsers — массив профилей (--user-data-dir).
 *   6) hideAddressBar — режим отображения адресной строки у DeepSeek-окон.
 *   7) extensionDir — каталог пользовательского расширения, которое
 *      подключается к КАЖДОМУ запуску Chrome через --load-extension.
 *
 * НОВОЕ:
 *   • Сеттеры для всех полей, которые меняются из UI (SettingsDialog).
 *   • save() — сохраняет текущие значения в тот же config.json, из которого
 *     был загружен (или в новый, если load() не вызывался). Формат — чистый
 *     JSON без комментариев (комментарии теряются при первом сохранении
 *     из UI; это ожидаемо — GUI-настройки сами по себе документированы).
 *   • getConfigFile() — путь к файлу, из которого загружались настройки
 *     (нужен SettingsDialog для отображения).
 *   • parseFromJson() теперь читает autoLaunchBrowsers (раньше поле
 *     было объявлено, но не парсилось — фактически всегда false).
 */
public final class Config {

    public static final int DEFAULT_PORT = 11434;

    private static volatile Config INSTANCE = null;

    /** Файл, из которого загружена конфигурация (для save()). */
    private static volatile File configFile = null;

    // ============================================================
    //  Шаблон config.json (создаётся при первом запуске / если файл пуст).
    //  Прямые слеши '/' в путях работают и на Windows, и на Linux.
    // ============================================================
    private static final String DEFAULT_CONFIG_TEMPLATE = """
{
    // HTTP-порт сервера (Ollama API + bridge)
    "port": 11434,

    // Таймаут watchdog: сколько ждём stream-done от браузера (мс)
    "watchdogTimeoutMs": 120000,

    // Максимальный размер одного вложения (байт)
    "maxFileBytes": 20971520,

    // Максимальный суммарный размер всех вложений (байт)
    "maxTotalBytes": 52428800,

    /* Ширина консоли для word-wrap.
       Приоритет: -Dds.console.width > env COLUMNS > это значение. */
    "consoleWidth": 120,

    // Печатать входящие JSON-запросы (или задайте --debug)
    "debug": false,

    // URL, который открывают браузеры (в режиме --app)
    "deepseekUrl": "https://chat.deepseek.com/",

    // Имя модели в Ollama / OpenAI API
    "modelName": "DeepSeekCloud",

    /* Папка пользовательского Chrome-расширения (unpacked).
       Если задана и существует — при КАЖДОМ запуске Chrome будут
       добавлены флаги --load-extension=<dir> и --disable-extensions-except=<dir>.
       null / "" = расширение не подключать.
       Пример: "C:/JavaProject/LLM_adapter_deepseek/extension" */
    "extensionDir": null,

    /* ============================================================
       ПУТЬ К ИСПОЛНЯЕМОМУ ФАЙЛУ БРАУЗЕРА.

       ВАЖНО: --load-extension игнорируется стабильным Chrome 137+.
       Для работы автоподключения расширения укажите путь к
       Chrome for Testing или Chromium.

       Примеры:
         Windows: "C:/ChromeForTesting/chrome-win64/chrome.exe"
                  "C:/Program Files/Google/Chrome/Application/chrome.exe"
         Linux:   "/opt/google/chrome/chrome"
                  "/usr/bin/google-chrome-stable"
       ============================================================ */
    "chromePathWindows": "",
    "chromePathLinux": "",

    /* ============================================================
       СКРЫТЬ АДРЕСНУЮ СТРОКУ (режим --app).
       ============================================================ */
    "hideAddressBar": false,

    /* ============================================================
       СПИСОК ПРОФИЛЕЙ (--user-data-dir).
       ============================================================ */
    "browsers": [],

    /* Почтовый клиент — открывается ОТДЕЛЬНЫМ окном в обычном режиме.
       null или "" = не открывать. */
    "mailClientUrl": null,

    /* Админка почты — аналогично.
       null или "" = не открывать. */
    "mailAdminUrl": null
}
""";

    // -------- поля конфигурации --------
    private int     port              = DEFAULT_PORT;
    private long    watchdogTimeoutMs = 120_000L;
    private long    maxFileBytes      = 20L * 1024 * 1024;
    private long    maxTotalBytes     = 50L * 1024 * 1024;
    private int     consoleWidth      = 120;
    private boolean debug             = false;
    private String  modelName         = "DeepSeekCloud";
    private String  deepseekUrl       = "https://chat.deepseek.com/";
    private String  mailClientUrl     = "";
    private String  mailAdminUrl      = "";
    private String  extensionDir      = "";

    private String  chromePathWindows = "";
    private String  chromePathLinux   = "";
    private boolean hideAddressBar    = false;
    private boolean autoLaunchBrowsers = false;

    private List<BrowserConfig> browsers = Collections.emptyList();

    private Config() {}

    public static Config get() {
        if (INSTANCE == null) {
            synchronized (Config.class) {
                if (INSTANCE == null) INSTANCE = new Config();
            }
        }
        return INSTANCE;
    }

    // ============================================================
    //  Загрузка
    // ============================================================
    public static synchronized void load(File file) throws IOException {
        Config c = new Config();

        if (file == null) {
            synchronized (Config.class) { INSTANCE = c; configFile = null; }
            return;
        }

        boolean created = false;

        if (!file.isFile()) {
            writeDefaultConfig(file);
            created = true;
        }

        String raw = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);

        if (raw.isBlank()) {
            writeDefaultConfig(file);
            raw = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
            created = true;
        }

        if (created) {
            System.out.println("[CONFIG] created default config: " + file.getAbsolutePath());
        }

        // Удаляем комментарии — org.json их не понимает.
        String json = stripJsonComments(raw);

        JSONObject obj;
        try {
            obj = new JSONObject(json);
        } catch (JSONException e) {
            printJsonError(json, e);
            throw e;
        }
        c.parseFromJson(obj);

        synchronized (Config.class) {
            INSTANCE = c;
            configFile = file;
        }
    }

    /**
     * Удаляет из текста JSON-комментарии:
     *   // ... до конца строки
     *   / * ... * /
     * При этом строковые литералы ("...") обрабатываются как атомарные
     * (с учётом экранирования \"), поэтому "https://..." и
     * "кавычки внутри строк" не трогаются.
     */
    static String stripJsonComments(String src) {
        if (src == null || src.isEmpty()) return src;

        StringBuilder out = new StringBuilder(src.length());
        int i = 0, n = src.length();
        boolean inString = false;

        while (i < n) {
            char c = src.charAt(i);

            if (inString) {
                out.append(c);
                if (c == '\\' && i + 1 < n) {
                    out.append(src.charAt(i + 1));
                    i += 2;
                    continue;
                }
                if (c == '"') inString = false;
                i++;
                continue;
            }

            if (c == '"') {
                inString = true;
                out.append(c);
                i++;
                continue;
            }

            if (c == '/' && i + 1 < n) {
                char c2 = src.charAt(i + 1);

                if (c2 == '/') {
                    i += 2;
                    while (i < n && src.charAt(i) != '\n') i++;
                    continue;
                }

                if (c2 == '*') {
                    i += 2;
                    while (i + 1 < n && !(src.charAt(i) == '*' && src.charAt(i + 1) == '/')) {
                        if (src.charAt(i) == '\n') out.append('\n');
                        i++;
                    }
                    i = Math.min(i + 2, n);
                    continue;
                }
            }

            out.append(c);
            i++;
        }
        return out.toString();
    }

    private static void printJsonError(String json, JSONException e) {
        int line = 1, col = 1;
        String msg = String.valueOf(e.getMessage());
        try {
            int at = msg.indexOf(" at ");
            if (at > 0) {
                int pos = Integer.parseInt(msg.substring(at + 4).replaceAll("[^0-9].*$", ""));
                for (int k = 0; k < Math.min(pos, json.length()); k++) {
                    if (json.charAt(k) == '\n') { line++; col = 1; }
                    else col++;
                }
            }
        } catch (Exception ignored) {}
        System.err.println("[CONFIG] JSON parse error at line " + line + ", col " + col
                + ": " + e.getMessage());
    }

    private static void writeDefaultConfig(File file) throws IOException {
        File parent = file.getParentFile();
        if (parent != null && !parent.exists()) {
            //noinspection ResultOfMethodCallIgnored
            parent.mkdirs();
        }
        Files.write(file.toPath(),
                DEFAULT_CONFIG_TEMPLATE.getBytes(StandardCharsets.UTF_8));
    }

    // ============================================================
    //  Сохранение
    // ============================================================
    /**
     * Сохраняет текущие значения в тот же config.json, из которого
     * загружались настройки. Если load() не вызывался или был передан
     * null — сохранение в стандартный путь относительно CWD не выполняется
     * (печатается предупреждение).
     *
     * Формат — чистый JSON с отступом 2 (комментарии не сохраняются:
     * после первого сохранения из UI файл будет без них; это ожидаемо,
     * GUI-настройки документируют себя сами).
     */
    public synchronized void save() throws IOException {
        File f = configFile;
        if (f == null) {
            throw new IOException("Config: файл не задан (load() не вызывался)");
        }

        JSONObject o = toJsonObject();
        Files.write(f.toPath(),
                o.toString(2).getBytes(StandardCharsets.UTF_8));
        System.out.println("[CONFIG] saved: " + f.getAbsolutePath());
    }

    /**
     * Возвращает путь к текущему config.json (null, если load не вызывался).
     */
    public static File getConfigFile() {
        return configFile;
    }

    // ============================================================
    //  Парсинг
    // ============================================================
    private void parseFromJson(JSONObject obj) {
        this.port              = obj.optInt("port", DEFAULT_PORT);
        this.watchdogTimeoutMs = obj.optLong("watchdogTimeoutMs", 120_000L);
        this.maxFileBytes      = obj.optLong("maxFileBytes", 20L * 1024 * 1024);
        this.maxTotalBytes     = obj.optLong("maxTotalBytes", 50L * 1024 * 1024);
        this.consoleWidth      = obj.optInt("consoleWidth", 120);
        this.debug             = obj.optBoolean("debug", false);
        this.modelName         = obj.optString("modelName", "DeepSeekCloud");
        this.deepseekUrl       = obj.optString("deepseekUrl", "https://chat.deepseek.com/");
        this.mailClientUrl     = obj.optString("mailClientUrl", "");
        this.mailAdminUrl      = obj.optString("mailAdminUrl", "");

        // extensionDir: null или строка
        if (obj.isNull("extensionDir") || !obj.has("extensionDir")) {
            this.extensionDir = "";
        } else {
            this.extensionDir = obj.optString("extensionDir", "");
        }

        this.chromePathWindows = obj.optString("chromePathWindows", "");
        this.chromePathLinux   = obj.optString("chromePathLinux",   "");
        this.hideAddressBar    = obj.optBoolean("hideAddressBar", false);

        // ИСПРАВЛЕНО: autoLaunchBrowsers теперь реально читается
        this.autoLaunchBrowsers = obj.optBoolean("autoLaunchBrowsers", false);

        // browsers: массив строк или объектов {"userDataDir": "..."}
        List<BrowserConfig> list = new ArrayList<>();
        JSONArray arr = obj.optJSONArray("browsers");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                Object o = arr.opt(i);
                if (o == null) continue;
                if (o instanceof String) {
                    String s = ((String) o).trim();
                    if (!s.isEmpty()) list.add(new BrowserConfig(s));
                } else if (o instanceof JSONObject) {
                    JSONObject b = (JSONObject) o;
                    String dir = b.optString("userDataDir", "").trim();
                    if (!dir.isEmpty()) list.add(new BrowserConfig(dir));
                }
            }
        }
        this.browsers = list.isEmpty() ? Collections.emptyList() : list;
    }

    /**
     * Собирает JSONObject из текущих значений.
     * Используется save(). Порядок полей повторяет шаблон
     * (для удобства ручного чтения после сохранения из UI).
     */
    private JSONObject toJsonObject() {
        JSONObject o = new JSONObject();

        o.put("port",              port);
        o.put("watchdogTimeoutMs", watchdogTimeoutMs);
        o.put("maxFileBytes",      maxFileBytes);
        o.put("maxTotalBytes",     maxTotalBytes);
        o.put("consoleWidth",      consoleWidth);
        o.put("debug",             debug);
        o.put("deepseekUrl",       deepseekUrl);
        o.put("modelName",         modelName);

        // extensionDir: null если пусто (соответствует шаблону)
        if (extensionDir == null || extensionDir.isEmpty()) {
            o.put("extensionDir", JSONObject.NULL);
        } else {
            o.put("extensionDir", extensionDir);
        }

        o.put("chromePathWindows", chromePathWindows);
        o.put("chromePathLinux",   chromePathLinux);
        o.put("hideAddressBar",    hideAddressBar);
        o.put("autoLaunchBrowsers", autoLaunchBrowsers);

        JSONArray arr = new JSONArray();
        if (browsers != null) {
            for (BrowserConfig bc : browsers) {
                if (bc != null && bc.isValid()) {
                    JSONObject b = new JSONObject();
                    b.put("userDataDir", bc.userDataDir);
                    arr.put(b);
                }
            }
        }
        o.put("browsers", arr);

        if (mailClientUrl == null || mailClientUrl.isEmpty()) {
            o.put("mailClientUrl", JSONObject.NULL);
        } else {
            o.put("mailClientUrl", mailClientUrl);
        }
        if (mailAdminUrl == null || mailAdminUrl.isEmpty()) {
            o.put("mailAdminUrl", JSONObject.NULL);
        } else {
            o.put("mailAdminUrl", mailAdminUrl);
        }

        return o;
    }

    // ============================================================
    //  Геттеры
    // ============================================================
    public int     getPort()              { return port; }
    public long    getWatchdogTimeoutMs() { return watchdogTimeoutMs; }
    public long    getMaxFileBytes()      { return maxFileBytes; }
    public long    getMaxTotalBytes()     { return maxTotalBytes; }
    public int     getConsoleWidth()      { return consoleWidth; }
    public boolean isDebug()              { return debug; }
    public String  getModelName()         { return modelName; }
    public String  getDeepseekUrl()       { return deepseekUrl; }
    public String  getMailClientUrl()     { return mailClientUrl; }
    public String  getMailAdminUrl()      { return mailAdminUrl; }
    public String  getExtensionDir()      { return extensionDir; }

    public String  getChromePathWindows() { return chromePathWindows; }
    public String  getChromePathLinux()   { return chromePathLinux; }
    public boolean isHideAddressBar()     { return hideAddressBar; }
    public boolean isAutoLaunchBrowsers() { return autoLaunchBrowsers; }

    /** Путь к браузеру для текущей ОС (Windows/Linux). */
    public String getChromePath() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (os.contains("win")) return chromePathWindows;
        if (os.contains("nux") || os.contains("nix") || os.contains("aix"))
            return chromePathLinux;
        return "";
    }

    public List<BrowserConfig> getBrowsers() { return browsers; }

    // ============================================================
    //  Сеттеры (для SettingsDialog)
    // ============================================================
    public void setExtensionDir(String v) {
        this.extensionDir = (v == null) ? "" : v.trim();
    }
    public void setChromePathWindows(String v) {
        this.chromePathWindows = (v == null) ? "" : v.trim();
    }
    public void setChromePathLinux(String v) {
        this.chromePathLinux = (v == null) ? "" : v.trim();
    }
    public void setDeepseekUrl(String v) {
        this.deepseekUrl = (v == null || v.trim().isEmpty())
                ? "https://chat.deepseek.com/" : v.trim();
    }
    public void setModelName(String v) {
        this.modelName = (v == null || v.trim().isEmpty())
                ? "DeepSeekCloud" : v.trim();
    }
    public void setMailClientUrl(String v) {
        this.mailClientUrl = (v == null) ? "" : v.trim();
    }
    public void setMailAdminUrl(String v) {
        this.mailAdminUrl = (v == null) ? "" : v.trim();
    }
    public void setHideAddressBar(boolean v)     { this.hideAddressBar = v; }
    public void setDebug(boolean v)              { this.debug = v; }
    public void setAutoLaunchBrowsers(boolean v) { this.autoLaunchBrowsers = v; }
}