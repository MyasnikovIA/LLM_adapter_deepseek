package ru.miacomsoft.rdp.android_server.bridge;

import org.json.JSONObject;
import ru.miacomsoft.rdp.android_server.blitz.BlitzAccountManager;

import java.util.Collections;
import java.util.Set;
import java.util.concurrent.BlockingDeque;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Очередь команд + жизненный цикл активного стрима + роутинг чанков.
 *
 * ИСПРАВЛЕНО (главная причина «запрос не попал в чат»):
 *   Ситуация: браузер запустился, но плагин не подключился
 *   (stable Chrome 137+ игнорирует --load-extension → вкладка
 *   никогда не появляется в TabRegistry).
 *
 *   Раньше: enqueue() → trySendNext() → TabRegistry.pickActiveForDispatch() == null
 *           → retryDeadline == 0 → молча выходим.
 *           Команда остаётся в очереди навсегда, запрос к Ollama висит.
 *
 *   Теперь:
 *   • enqueue() ВСЕГДА ставит retryDeadline, если его ещё нет — начинаем
 *     ждать появления вкладки сразу.
 *   • Добавлен onBrowserFailedForAccount(accountId, reason) — вызывается
 *     из LaunchedBrowserRegistry.tick(), когда плагин так и не подключился
 *     или «замолчал». Метод возвращает активную команду обратно в очередь
 *     и зовёт BlitzAccountManager.ensureStarted() — запускается следующий
 *     аккаунт из списка.
 *   • watchdogTick() теперь корректно обрабатывает состояние
 *     «awaitingResponse, но активной вкладки нет» — по истечении
 *     NO_TAB_TIMEOUT_MS повторяет ensureStarted().
 */
public final class CommandDispatcher {

    private static final BlockingDeque<PendingCommand> commandQueue = new LinkedBlockingDeque<>();
    private static final ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(1);

    /** До какого времени мы готовы ждать появления новой вкладки (10 минут). */
    private static volatile long retryDeadline = 0;
    private static final long MAX_WAIT_MS = 600_000L; // 10 минут

    /**
     * Если команда ждёт уже > NO_TAB_TIMEOUT_MS, но ни одной вкладки
     * в TabRegistry не появилось — считаем попытку провалившейся и
     * просим BlitzAccountManager перейти к следующему аккаунту.
     */
    private static final long NO_TAB_TIMEOUT_MS = 20_000L; // 20 сек

    /** Время последнего «пинга» ensureStarted из watchdog. */
    private static volatile long lastNoTabRetryAt = 0;

    private static volatile String  activeStreamId      = null;
    private static volatile String  activeStreamType    = null;
    private static volatile StreamListener activeListener = null;
    private static volatile boolean activeFromStdin     = false;
    private static volatile boolean activeIsChatCommand = false;
    private static volatile boolean awaitingResponse    = false;
    private static volatile long    lastActivityAt      = System.currentTimeMillis();

    private static volatile String activeServingTabId = null;
    private static volatile String activeCommandType  = null;
    private static volatile PendingCommand activePendingCommand = null;

    private static final Object streamLock = new Object();
    private static final Set<String> rejectedStreams =
            Collections.newSetFromMap(new ConcurrentHashMap<>());

    private CommandDispatcher() {}

    // ============================================================
    //  Управление задержкой
    // ============================================================
    public static synchronized void scheduleRetry(long delayMs) {
        // Каждый новый лимит продлевает общий таймаут ожидания
        retryDeadline = System.currentTimeMillis() + MAX_WAIT_MS;

        scheduler.schedule(() -> {
            ConsoleWriter.get().ensureNewline();
            System.out.println("[DISPATCHER] ⏳ " + (delayMs / 1000) + " сек прошло, ищем активную вкладку…");
            System.out.print("> "); System.out.flush();
            trySendNext();
        }, delayMs, TimeUnit.MILLISECONDS);
    }

    // ============================================================
    //  enqueue / dispatch
    // ============================================================
    public static synchronized void enqueue(PendingCommand cmd) {
        commandQueue.offer(cmd);
        // ИСПРАВЛЕНО: если ещё не ждём — начинаем ждать сразу.
        // Это лечит случай, когда браузер запущен, но плагин не подключился:
        // trySendNext() увидит retryDeadline > 0 и будет перезапускаться
        // каждые 1.5 сек до появления вкладки (или до таймаута).
        if (retryDeadline == 0) {
            retryDeadline = System.currentTimeMillis() + MAX_WAIT_MS;
        }
        trySendNext();
    }

    static synchronized void trySendNext() {
        if (awaitingResponse) return;

        BrowserTab c = TabRegistry.pickActiveForDispatch();
        if (c == null) {
            // Нет активной вкладки. Если мы в режиме ожидания — перезапускаем
            // себя через 1.5 секунды.
            if (retryDeadline > 0) {
                if (System.currentTimeMillis() > retryDeadline) {
                    // Время ожидания истекло (исчерпаны все аккаунты)
                    retryDeadline = 0;
                    StreamListener l = activeListener;
                    activeListener = null;
                    activePendingCommand = null;
                    if (l != null) {
                        try { l.onError("timeout: no active browser after 10 minutes"); } catch (Exception ignored) {}
                    }
                } else {
                    scheduler.schedule(() -> trySendNext(), 1500, TimeUnit.MILLISECONDS);
                }
            }
            return;
        }

        // Вкладка есть — отменяем режим ожидания
        retryDeadline = 0;

        PendingCommand cmd = commandQueue.poll();
        if (cmd == null) return;

        awaitingResponse = true;
        activeListener = cmd.listener;
        activeFromStdin = cmd.fromStdin;
        activeIsChatCommand = cmd.isChatCommand;
        activeServingTabId = c.tabId;
        activePendingCommand = cmd;
        lastActivityAt = System.currentTimeMillis();

        try {
            activeCommandType = new JSONObject(cmd.json).optString("type", "");
        } catch (Exception e) {
            activeCommandType = null;
        }

        c.queue.offer(cmd.json);
    }

    public static void touchActivity() {
        lastActivityAt = System.currentTimeMillis();
    }

    // ============================================================
    //  НОВОЕ: браузер не поднялся / плагин не подключился
    // ============================================================
    /**
     * Вызывается из LaunchedBrowserRegistry.tick(), когда:
     *   • плагин не подключился за PLUGIN_WAIT_TIMEOUT_MS;
     *   • плагин был, но heartbeat устарел (вкладка «тихо умерла»).
     *
     * Действия:
     *   1) если есть активная команда — возвращаем её в очередь;
     *   2) сбрасываем все active* флаги;
     *   3) просим BlitzAccountManager запустить следующий аккаунт
     *      (ensureStarted сам решит, нужен ли новый запуск);
     *   4) планируем trySendNext через 3 сек — на случай, если новый
     *      браузер поднимется быстро.
     *
     * Без этого метода запрос к Ollama висел до истечения watchdog
     * (120 сек), а иногда — до 10-минутного MAX_WAIT_MS.
     */
    public static synchronized void onBrowserFailedForAccount(String accountId, String reason) {
        if (accountId == null) return;

        boolean hasWaitingWork = awaitingResponse
                || !commandQueue.isEmpty()
                || activePendingCommand != null;

        ConsoleWriter.get().ensureNewline();
        System.out.println("[DISPATCHER] onBrowserFailedForAccount: account=" + accountId
                + " reason=" + (reason == null ? "?" : reason)
                + " hasWaitingWork=" + hasWaitingWork);
        System.out.print("> "); System.out.flush();

        if (!hasWaitingWork) {
            // Просто помечаем и не плодим окон — следующий запрос сам поднимет браузер
            return;
        }

        PendingCommand retryCmd = null;
        StreamListener oldListener = null;

        synchronized (streamLock) {
            if (awaitingResponse && activePendingCommand != null) {
                retryCmd = activePendingCommand;
                oldListener = activeListener;
            }
            activeListener = null;
            awaitingResponse = false;
            activeFromStdin = false;
            activeIsChatCommand = false;
            activeServingTabId = null;
            activeStreamId = null;
            activeStreamType = null;
            activeCommandType = null;
            activePendingCommand = null;
        }

        if (retryCmd != null) {
            commandQueue.offerFirst(retryCmd);
            System.out.println("[DISPATCHER] команда возвращена в очередь (account="
                    + accountId + ")");
            System.out.print("> "); System.out.flush();
            // Старый listener не получает onError — его заменит новый,
            // когда команда реально отправится в новую вкладку.
        } else if (oldListener != null) {
            // На всякий случай: если activePendingCommand не было, но
            // listener — был (теоретически невозможно, но defensive).
            try { oldListener.onError("browser failed: " + reason); } catch (Exception ignored) {}
        }

        // Следующий аккаунт. ensureStarted сам проверит:
        //   • stopped — не запускает;
        //   • есть живая вкладка — не запускает;
        //   • launching — не запускает параллельно;
        //   • иначе — launchNext().
        try {
            BlitzAccountManager.ensureStarted();
        } catch (Exception ex) {
            System.err.println("[DISPATCHER] ensureStarted failed: " + ex.getMessage());
        }

        // На случай, если новый браузер поднимется очень быстро —
        // повторим попытку через 3 сек.
        scheduleRetry(3000);
    }

    // ============================================================
    //  watchdog
    // ============================================================
    public static void watchdogTick() {
        // ---- 1) Классический watchdog: ждём stream-done слишком долго ----
        if (awaitingResponse
                && System.currentTimeMillis() - lastActivityAt > BridgeConstants.WATCHDOG_TIMEOUT_MS) {

            StreamListener l;
            boolean wasStdin;

            synchronized (streamLock) {
                l = activeListener;
                wasStdin = activeFromStdin;
                activeListener = null;
                awaitingResponse = false;
                activeFromStdin = false;
                activeIsChatCommand = false;
                activeServingTabId = null;
                activeStreamId   = null;
                activeStreamType = null;
                activeCommandType = null;
                activePendingCommand = null;
            }

            if (l != null) {
                try { l.onError("watchdog timeout"); } catch (Exception ignored) {}
            } else if (wasStdin) {
                ConsoleWriter.get().ensureNewline();
                System.out.println("[!] watchdog timeout");
                System.out.print("> ");
                System.out.flush();
            }
            trySendNext();
            return;
        }

        // ---- 2) НОВОЕ: ждём вкладку слишком долго, но её всё нет ----
        // (awaitingResponse=false, но в очереди есть команда,
        //  retryDeadline ещё активен — значит, браузер запускается,
        //  но плагин не подключается).
        if (!awaitingResponse
                && retryDeadline > 0
                && !commandQueue.isEmpty()
                && TabRegistry.pickActiveForDispatch() == null) {

            long now = System.currentTimeMillis();
            // Дёргаем ensureStarted не чаще раза в NO_TAB_TIMEOUT_MS —
            // чтобы не спамить запусками (LaunchedBrowserRegistry.tick
            // даст «plugin missing» через 60 сек, но мы можем подождать
            // и меньше, чтобы ускорить ротацию).
            if (now - lastNoTabRetryAt > NO_TAB_TIMEOUT_MS) {
                lastNoTabRetryAt = now;

                ConsoleWriter.get().ensureNewline();
                System.out.println("[DISPATCHER] нет вкладки " + (NO_TAB_TIMEOUT_MS / 1000)
                        + " сек, а в очереди " + commandQueue.size() + " команд —"
                        + " пробуем следующий аккаунт");
                System.out.print("> "); System.out.flush();

                try {
                    BlitzAccountManager.ensureStarted();
                } catch (Exception ex) {
                    System.err.println("[DISPATCHER] ensureStarted failed: " + ex.getMessage());
                }
            }
        }
    }

    // ============================================================
    //  /log: stream chunks
    // ============================================================
    public static void onStreamChunk(String sid, String text, String sType) {
        if (sid.isEmpty()) return;

        ConsoleWriter cw = ConsoleWriter.get();
        StreamListener l;

        synchronized (streamLock) {
            if (rejectedStreams.contains(sid)) return;

            if (activeStreamId == null) {
                activeStreamId = sid;
                activeStreamType = null;
            } else if (!activeStreamId.equals(sid)) {
                rejectedStreams.add(sid);
                return;
            }

            if (!sType.equals(activeStreamType)) {
                if (activeStreamType != null) cw.finishStream();
                cw.printTag("THINK".equals(sType) ? "[THINK] " : "[DEEPSEEK] ");
                activeStreamType = sType;
            }
            cw.appendStreamText(text);

            l = activeListener;
        }

        if (l != null) {
            try {
                l.onChunk(text, sType);
            } catch (Exception e) {
                System.err.println("[DISPATCHER] listener.onChunk failed: " + e.getMessage());
            }
        }
    }

    public static void onStreamDone(String sid) {
        if (sid.isEmpty()) return;
        StreamListener l = null;
        boolean wasStdin = false;

        synchronized (streamLock) {
            if (rejectedStreams.remove(sid)) return;
            boolean wasActive = sid.equals(activeStreamId);
            boolean orphan = (activeStreamId == null && awaitingResponse);

            if (wasActive || orphan) {
                if (wasActive && activeStreamType != null) {
                    ConsoleWriter.get().finishStream();
                }
                activeStreamId = null;
                activeStreamType = null;
                activeServingTabId = null;
                l = activeListener;
                wasStdin = activeFromStdin;
                activeListener = null;
                awaitingResponse = false;
                activeFromStdin = false;
                activeIsChatCommand = false;
                activeCommandType = null;
                activePendingCommand = null;
            }
        }

        if (l != null) {
            try { l.onDone(); } catch (Exception e) {
                System.err.println("[DISPATCHER] listener.onDone failed: " + e.getMessage());
            }
        }

        trySendNext();

        if (wasStdin) {
            System.out.print("> ");
            System.out.flush();
        }
    }

    // ============================================================
    //  /log: result
    // ============================================================
    public static void onResult(String text) {
        if (text == null) text = "";
        if (text.startsWith("sent:")) return;

        if ("send".equals(activeCommandType)) {
            return;
        }

        StreamListener l;
        synchronized (streamLock) {
            l = activeListener;
            activeListener = null;
            awaitingResponse = false;
            activeFromStdin = false;
            activeIsChatCommand = false;
            activeServingTabId = null;
            activeStreamId   = null;
            activeStreamType = null;
            activeCommandType = null;
            activePendingCommand = null;
        }

        ConsoleWriter.get().ensureNewline();

        if (l != null) {
            try { l.onDone(); } catch (Exception e) {
                System.err.println("[DISPATCHER] listener.onDone failed: " + e.getMessage());
            }
        } else {
            System.out.println("✓ " + text);
            System.out.print("> ");
            System.out.flush();
        }

        trySendNext();
    }

    // ============================================================
    //  /log: error
    // ============================================================
    public static void onError(String text) {
        StreamListener l;
        synchronized (streamLock) {
            l = activeListener;
            activeListener = null;
            awaitingResponse = false;
            activeFromStdin = false;
            activeIsChatCommand = false;
            activeServingTabId = null;
            activeStreamId   = null;
            activeStreamType = null;
            activeCommandType = null;
            activePendingCommand = null;
        }

        ConsoleWriter.get().ensureNewline();

        if (text != null && !text.isEmpty()) {
            System.out.println("[!] " + text);
        }
        System.out.print("> ");
        System.out.flush();

        if (l != null) {
            try { l.onError(text); } catch (Exception e) {
                System.err.println("[DISPATCHER] listener.onError failed: " + e.getMessage());
            }
        }
        trySendNext();
    }

    // ============================================================
    //  /log: bye
    // ============================================================
    public static void onBye(String tabId, String reason) {
        if (tabId == null || tabId.isEmpty()) return;

        BrowserTab c = TabRegistry.findClient(tabId);
        if (c != null) {
            c.closeReason = reason == null ? "" : reason;
            c.active = false;
            c.queue.offer("__close__");
            TabRegistry.removeClient(c);
        }

        TabRegistry.clearSelectedIf(tabId);

        boolean wasServing = tabId.equals(activeServingTabId);
        boolean skipTrySendNext = false;

        if (wasServing) {
            StreamListener l;
            boolean wasStdin;
            PendingCommand retryCmd = null;

            synchronized (streamLock) {
                l = activeListener;
                wasStdin = activeFromStdin;

                boolean isLimit = reason != null && (reason.contains("token-limit") || reason.contains("pagehide"));
                if (activeIsChatCommand && isLimit && activePendingCommand != null) {
                    retryCmd = activePendingCommand;
                    activeListener = null;
                } else {
                    activeListener = null;
                }

                awaitingResponse = false;
                activeFromStdin = false;
                activeIsChatCommand = false;
                activeServingTabId = null;
                activeStreamId = null;
                activeStreamType = null;
                activeCommandType = null;
                activePendingCommand = null;
            }

            if (retryCmd != null) {
                ConsoleWriter.get().ensureNewline();
                System.out.println("[DISPATCHER] вкладка закрыта, возвращаем команду в очередь…");
                System.out.print("> "); System.out.flush();
                commandQueue.offerFirst(retryCmd);
                scheduleRetry(5000);
                skipTrySendNext = true;
            } else if (l != null) {
                try { l.onError("tab closed: " + BridgeUtils.shortId(tabId)); }
                catch (Exception ignored) {}
            } else if (wasStdin) {
                ConsoleWriter.get().ensureNewline();
                System.out.println("[!] tab closed: " + BridgeUtils.shortId(tabId));
                System.out.print("> ");
                System.out.flush();
            }
        }

        ConsoleWriter.get().ensureNewline();
        System.out.println("[BYE] tab " + BridgeUtils.shortId(tabId)
                + " closed" + (reason != null && !reason.isEmpty() ? " (" + reason + ")" : ""));
        System.out.print("> ");
        System.out.flush();

        if (!skipTrySendNext) {
            trySendNext();
        }
    }

    // ============================================================
    //  /log: token-limit
    // ============================================================
    public static void onTokenLimit(String tabId, String resetOn) {
        BrowserTab c = TabRegistry.findClient(tabId);
        if (c == null) return;
        boolean wasFirstTime = !c.tokenExhausted;
        c.tokenExhausted = true;

        boolean wasServing = tabId.equals(activeServingTabId) && awaitingResponse;
        StreamListener l = null;
        boolean wasStdin = false;
        PendingCommand retryCmd = null;

        if (wasServing) {
            synchronized (streamLock) {
                l = activeListener;
                wasStdin = activeFromStdin;

                if (activeIsChatCommand && activePendingCommand != null) {
                    retryCmd = activePendingCommand;
                    activeListener = null;
                } else {
                    activeListener = null;
                }

                awaitingResponse = false;
                activeFromStdin = false;
                activeIsChatCommand = false;
                activeServingTabId = null;
                activeStreamId = null;
                activeStreamType = null;
                activeCommandType = null;
                activePendingCommand = null;
            }
        }

        if (wasFirstTime) {
            ConsoleWriter.get().ensureNewline();
            System.out.println("[LIMIT] tab " + BridgeUtils.shortId(tabId)
                    + " hit usage limit. Reset: " + (resetOn.isEmpty() ? "?" : resetOn));
            System.out.print("> ");
            System.out.flush();
        }

        if (wasServing) {
            TabRegistry.clearSelectedIf(tabId);
            if (retryCmd != null) {
                System.out.println("[DISPATCHER] лимит, возвращаем команду в очередь и продлеваем ожидание…");
                System.out.print("> "); System.out.flush();
                commandQueue.offerFirst(retryCmd);
                // Продлеваем ожидание (если это 2-й, 3-й лимит подряд)
                scheduleRetry(5000);
                // НЕ вызываем trySendNext сразу
            } else if (l != null) {
                try { l.onError("usage limit reached: " + resetOn); } catch (Exception ignored) {}
                trySendNext();
            } else if (wasStdin) {
                ConsoleWriter.get().ensureNewline();
                System.out.println("[!] usage limit reached: " + resetOn);
                System.out.print("> ");
                System.out.flush();
                trySendNext();
            }
        }
    }

    // ============================================================
    //  SSE disconnect
    // ============================================================
    public static synchronized void clearServingTabIf(String tabId) {
        if (tabId != null && tabId.equals(activeServingTabId)) {
            activeServingTabId = null;
        }
    }
}