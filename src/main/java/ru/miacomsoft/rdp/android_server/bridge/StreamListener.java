package ru.miacomsoft.rdp.android_server.bridge;

public interface StreamListener {
    void onChunk(String text, String type);
    void onDone();
    void onError(String message);
}