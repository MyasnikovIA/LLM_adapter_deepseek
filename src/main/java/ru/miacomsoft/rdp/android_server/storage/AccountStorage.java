package ru.miacomsoft.rdp.android_server.storage;

import org.json.JSONArray;
import org.json.JSONObject;
import ru.miacomsoft.rdp.android_server.model.Account;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.ArrayList;
import java.util.List;

/**
 * Хранилище аккаунтов в data/accounts.json (UTF-8, отступ 2).
 */
public class AccountStorage {

    private final Path file;
    private final List<Account> accounts = new ArrayList<>();

    public AccountStorage(Path file) {
        this.file = file;
    }

    public Path getFile() { return file; }
    public List<Account> getAccounts() { return accounts; }

    public List<Account> getActive() {
        List<Account> r = new ArrayList<>();
        for (Account a : accounts) if (!a.hidden) r.add(a);
        return r;
    }

    public void load() throws IOException {
        accounts.clear();
        if (!Files.exists(file)) {
            save(); // создадим пустой файл при первом запуске
            return;
        }
        String text = Files.readString(file, StandardCharsets.UTF_8);
        if (text.isBlank()) return;
        JSONObject root = new JSONObject(text);
        JSONArray arr = root.optJSONArray("accounts");
        if (arr == null) return;
        for (int i = 0; i < arr.length(); i++) {
            accounts.add(Account.fromJson(arr.getJSONObject(i)));
        }
    }

    public void save() throws IOException {
        JSONArray arr = new JSONArray();
        for (Account a : accounts) arr.put(a.toJson());

        JSONObject root = new JSONObject();
        root.put("_comment", "База аккаунтов DeepSeek. Поле hidden=true — использован/скрыт.");
        root.put("_updated", java.time.LocalDateTime.now().toString());
        root.put("accounts", arr);

        Path parent = file.toAbsolutePath().getParent();
        if (parent != null) Files.createDirectories(parent);

        // 2 пробела — читаемый отступ
        Files.writeString(file, root.toString(2), StandardCharsets.UTF_8);
    }

    public void add(Account a)     { accounts.add(a); }
    public void remove(Account a)  { accounts.remove(a); }
}