package ru.miacomsoft.rdp.android_server.storage;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/**
 * Расширяемый список каналов (data/channels.json).
 * Используется в выпадающем списке "Канал" в окне настроек аккаунта.
 */
public class ChannelStorage {

    private static final List<String> DEFAULTS =
            Arrays.asList("LAN", "MOBILE_IVAN", "MOBYLE_LUDA");

    private final Path file;
    private final List<String> channels = new ArrayList<>();

    public ChannelStorage(Path file) {
        this.file = file;
    }

    public Path getFile()             { return file; }
    public List<String> getChannels() { return channels; }

    public void load() throws IOException {
        channels.clear();
        if (!Files.exists(file)) {
            channels.addAll(DEFAULTS);
            save();
            return;
        }
        String text = Files.readString(file, StandardCharsets.UTF_8);
        if (text.isBlank()) {
            channels.addAll(DEFAULTS);
            return;
        }
        JSONObject root = new JSONObject(text);
        JSONArray arr = root.optJSONArray("channels");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                String s = arr.optString(i, "").trim();
                if (!s.isEmpty() && !channels.contains(s)) channels.add(s);
            }
        }
        // Гарантируем наличие дефолтных — если кто-то удалил файл вручную
        for (String d : DEFAULTS) {
            if (!channels.contains(d)) channels.add(d);
        }
    }

    public void save() throws IOException {
        JSONObject root = new JSONObject();
        root.put("_comment", "Список каналов для аккаунтов. Можно расширять.");
        root.put("channels", new JSONArray(channels));
        Path parent = file.toAbsolutePath().getParent();
        if (parent != null) Files.createDirectories(parent);
        Files.writeString(file, root.toString(2), StandardCharsets.UTF_8);
    }

    /** Добавляет новый канал и сохраняет файл. Возвращает false, если канал уже был. */
    public boolean add(String channel) throws IOException {
        if (channel == null) return false;
        channel = channel.trim();
        if (channel.isEmpty()) return false;
        if (channels.contains(channel)) return false;
        channels.add(channel);
        save();
        return true;
    }
}