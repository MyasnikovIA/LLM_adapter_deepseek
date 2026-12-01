package ru.miacomsoft.rdp.android_server.model;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.*;

/**
 * Одна запись аккаунта DeepSeek.
 * Хранится в data/accounts.json в человекочитаемом виде.
 *
 * НОВОЕ: поля chromePath и extensionDir теперь являются
 * «per-account override» для глобальных настроек из Config:
 *
 *   chromePath:
 *     null / "" → использовать Config.getChromePath() (по умолчанию для ОС);
 *     непустое  → использовать это значение.
 *
 *   extensionDir:
 *     null      → наследовать из Config.getExtensionDir() (значение по умолчанию
 *                 для новых записей — «из настроек»);
 *     ""        → НЕ подключать расширение для этой записи (явный отказ);
 *     непустое  → подключать расширение из этого каталога.
 */
public class Account {

    public static final String DEFAULT_URL =
            "https://chat.deepseek.com/sign_in";
    public static final String DEFAULT_CHROME =
            "C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe";

    public String id;            // UUID
    public String name;          // "George Brown"
    public String email;
    public String password;
    public String passwordExtra;
    public String url;

    /** Per-account путь к chrome.exe. null/"" → из Config. */
    public String chromePath;

    /**
     * Per-account каталог расширения.
     * null  → наследовать из Config.getExtensionDir();
     * ""    → без плагина для этой записи;
     * иначе → путь к каталогу расширения.
     */
    public String extensionDir;

    public String profileDir;
    public String comment;

    /** Скрыть из основного вида (не синоним «использован», просто фильтр). */
    public boolean hidden;

    /** Дата последнего запуска/использования (ISO YYYY-MM-DD). */
    public String lastUsed;

    /** История всех дат использования. */
    public List<String> usageHistory = new ArrayList<>();

    // ---------- Жизненный цикл ----------

    /** Когда аккаунт был создан (ISO YYYY-MM-DD). */
    public String createdDate;

    /** Канал: LAN / MOBILE_IVAN / MOBYLE_LUDA / любой добавленный вручную. */
    public String channel;

    /** Когда начал использоваться (ISO YYYY-MM-DD). */
    public String startedUsedDate;

    /** Когда полностью использован (ISO YYYY-MM-DD). Аккаунт остаётся в базе. */
    public String fullyUsedDate;

    public Account() {
        this.id = UUID.randomUUID().toString();
        this.url = DEFAULT_URL;
        this.chromePath = DEFAULT_CHROME;   // для совместимости со старым кодом
        this.extensionDir = null;           // null = наследовать из Config
        this.usageHistory = new ArrayList<>();
    }

    /** Автоматически подставляет путь к профилю по email. */
    public void autoFillProfileFromEmail() {
        if (email == null || email.isBlank()) return;
        String safe = email.trim().replaceAll("[^A-Za-z0-9._@\\-]", "_");
        this.profileDir = "C:\\ChromeForTesting\\Chrome_Profiles\\" + safe;
    }

    /** Помечает использование: обновляет lastUsed, историю и, если нужно, startedUsedDate. */
    public void markUsed(String isoDate) {
        this.lastUsed = isoDate;
        if (this.usageHistory == null) this.usageHistory = new ArrayList<>();
        if (!this.usageHistory.contains(isoDate)) {
            this.usageHistory.add(isoDate);
        }
        if (this.startedUsedDate == null || this.startedUsedDate.isBlank()) {
            this.startedUsedDate = isoDate;
        }
    }

    /** Вычисляемый статус: unused / active / used_up. */
    public String status() {
        if (fullyUsedDate != null && !fullyUsedDate.isBlank()) return "used_up";
        if (startedUsedDate != null && !startedUsedDate.isBlank()) return "active";
        return "unused";
    }

    /** Человекочитаемая подпись статуса для UI. */
    public String statusLabel() {
        switch (status()) {
            case "used_up": return "Исчерпан (блиц)";
            case "active":  return "Активен";
            default:        return "Не использован";
        }
    }

    // ---------- JSON ----------

    public JSONObject toJson() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("name", name);
        m.put("email", email);
        m.put("password", password);
        m.put("passwordExtra", passwordExtra);
        m.put("url", url);
        m.put("chromePath", chromePath);

        // extensionDir: null → не пишем ключ вовсе (наследование из Config);
        // "" → пишем как пустую строку (явный «без плагина»);
        // иначе → пишем путь.
        if (extensionDir == null) {
            m.put("extensionDir", JSONObject.NULL);
        } else {
            m.put("extensionDir", extensionDir);
        }

        m.put("profileDir", profileDir);
        m.put("comment", comment);
        m.put("channel", channel);
        m.put("hidden", hidden);
        m.put("createdDate", createdDate);
        m.put("startedUsedDate", startedUsedDate);
        m.put("fullyUsedDate", fullyUsedDate);
        m.put("lastUsed", lastUsed);
        m.put("usageHistory", usageHistory == null ? new JSONArray() : new JSONArray(usageHistory));
        return new JSONObject(m);
    }

    public static Account fromJson(JSONObject o) {
        Account a = new Account();
        a.id            = o.optString("id", UUID.randomUUID().toString());
        a.name          = o.optString("name", "");
        a.email         = o.optString("email", "");
        a.password      = o.optString("password", "");
        a.passwordExtra = o.optString("passwordExtra", "");
        a.url           = o.optString("url", DEFAULT_URL);
        a.chromePath    = o.optString("chromePath", DEFAULT_CHROME);

        // extensionDir: null или отсутствует → наследовать из Config;
        // "" → явный отказ; иначе — путь.
        if (o.has("extensionDir") && !o.isNull("extensionDir")) {
            a.extensionDir = o.optString("extensionDir", "");
        } else {
            a.extensionDir = null;
        }

        a.profileDir    = o.optString("profileDir", "");
        a.comment       = o.optString("comment", "");
        a.channel       = o.optString("channel", "");
        a.hidden        = o.optBoolean("hidden", false);
        a.createdDate     = o.has("createdDate")     ? o.optString("createdDate", null)     : null;
        a.startedUsedDate = o.has("startedUsedDate") ? o.optString("startedUsedDate", null) : null;
        a.fullyUsedDate   = o.has("fullyUsedDate")   ? o.optString("fullyUsedDate", null)   : null;
        a.lastUsed        = o.has("lastUsed")        ? o.optString("lastUsed", null)        : null;
        a.usageHistory  = new ArrayList<>();
        JSONArray hist  = o.optJSONArray("usageHistory");
        if (hist != null) {
            for (int i = 0; i < hist.length(); i++) a.usageHistory.add(hist.getString(i));
        }
        return a;
    }

    @Override
    public String toString() {
        return (name == null ? "" : name) + " <" + (email == null ? "" : email) + ">";
    }
}