package ru.miacomsoft.rdp.android_server.server;

import ru.miacomsoft.rdp.android_server.storage.AccountStorage;
import ru.miacomsoft.rdp.android_server.storage.ChannelStorage;

/**
 * Держит ссылки на хранилища, чтобы обработчики (static) могли их использовать.
 * Инициализируется один раз из Main.
 */
public final class PluginContext {

    private static volatile AccountStorage accountStorage;
    private static volatile ChannelStorage channelStorage;

    private PluginContext() {}

    public static void init(AccountStorage accounts, ChannelStorage channels) {
        accountStorage = accounts;
        channelStorage = channels;
    }

    public static AccountStorage accounts() {
        if (accountStorage == null) throw new IllegalStateException("PluginContext не инициализирован");
        return accountStorage;
    }

    public static ChannelStorage channels() {
        return channelStorage;
    }
}