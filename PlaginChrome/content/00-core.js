// content/00-core.js
// Guard + shared namespace + константы + BRIDGE_INFO + postLog/pluginPost.
// Загружается ПЕРВЫМ в isolated world (content scripts).
(function () {
  "use strict";

  const DS_HOST = "chat.deepseek.com";
  const PLUGIN_VERSION = "1.8.0";

  function isDeepSeekPage() {
    try {
      return location.protocol === "https:" && location.hostname === DS_HOST;
    } catch (_) {
      return false;
    }
  }

  if (!isDeepSeekPage()) return;
  if (window.top !== window) return;

  // ----- shared namespace -----
  const NS = window.__DS_CONTENT__ = window.__DS_CONTENT__ || {};
  NS.enabled = true;

  // ----- константы -----
  NS.DS_HOST = DS_HOST;
  NS.PLUGIN_VERSION = PLUGIN_VERSION;
  NS.TAG = "[DS-INTERCEPT]";

  NS.CHANNEL      = "__ds_stream_chunk__";
  NS.EVT_EXEC     = "__ds_execute_cmd__";
  NS.EVT_CONSOLE  = "__ds_console__";
  NS.EVT_RESULT   = "__ds_eval_result__";
  NS.EVT_READY    = "__ds_injected_ready__";
  NS.EVT_MODE_STATE  = "__ds_mode_state__";
  NS.EVT_TOKEN_LIMIT = "__ds_token_limit__";

  NS.SERVER = "http://127.0.0.1:11434";

  NS.RECONNECT_MS = 5000;
  NS.REGISTER_RETRY_MS = 8000;

  // ----- TAB_ID -----
  NS.TAB_ID = "tab-" + (
      (typeof crypto !== "undefined" && crypto.randomUUID)
          ? crypto.randomUUID()
          : (Date.now() + "-" + Math.random().toString(36).slice(2, 10))
  );

  // ============================================================
  //  BRIDGE_INFO (accountId / email / plugin-server) из URL или localStorage
  // ============================================================
  const BRIDGE_INFO_KEY = "__ds_bridge_info__";
  const BRIDGE_INFO = (function () {
    const params = new URLSearchParams(location.search);
    let accountId = params.get("accountId");
    let email     = params.get("email");
    let bridge    = params.get("bridge");

    if (accountId || email || bridge) {
      try {
        localStorage.setItem(BRIDGE_INFO_KEY,
            JSON.stringify({ accountId: accountId, email: email, bridge: bridge }));
      } catch (_) {}
    } else {
      try {
        const stored = localStorage.getItem(BRIDGE_INFO_KEY);
        if (stored) {
          const o = JSON.parse(stored);
          accountId = o.accountId;
          email     = o.email;
          bridge    = o.bridge;
        }
      } catch (_) {}
    }
    return {
      accountId: accountId || null,
      email:     email || null,
      bridge:    bridge || "http://127.0.0.1:11435"
    };
  })();

  NS.BRIDGE_INFO     = BRIDGE_INFO;
  NS.PLUGIN_SERVER   = BRIDGE_INFO.bridge;
  NS.URL_ACCOUNT_ID  = BRIDGE_INFO.accountId;
  NS.URL_EMAIL       = BRIDGE_INFO.email;

  // ============================================================
  //  postLog (async-очередь, чтобы не потерять порядок)
  // ============================================================
  let postQueue = Promise.resolve();

  NS.postLog = function (level, text, streamId, streamType) {
    if (!isDeepSeekPage()) return postQueue;
    const payload = { level: level, text: text, tabId: NS.TAB_ID };
    if (streamId) payload.streamId = streamId;
    if (streamType) payload.streamType = streamType;
    const body = JSON.stringify(payload);
    postQueue = postQueue.then(function () {
      return fetch(NS.SERVER + "/log", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: body
      }).catch(function () {});
    });
    return postQueue;
  };

  // ============================================================
  //  postTabOp — tab-op через sendBeacon (если возможно)
  // ============================================================
  NS.postTabOp = function (text) {
    if (!isDeepSeekPage()) return;
    try {
      const body = JSON.stringify({ level: "tab-op", text: text, tabId: NS.TAB_ID });
      if (navigator.sendBeacon) {
        const ok = navigator.sendBeacon(
            NS.SERVER + "/log",
            new Blob([body], { type: "application/json" })
        );
        if (ok) return;
      }
      fetch(NS.SERVER + "/log", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: body,
        keepalive: true
      }).catch(function () {});
    } catch (_) {}
  };

  // ============================================================
  //  pluginPost — обёртка над fetch к plugin-серверу (11435)
  // ============================================================
  NS.pluginPost = function (path, body) {
    if (!isDeepSeekPage()) return Promise.resolve(null);
    try {
      return fetch(NS.PLUGIN_SERVER + path, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(body)
      }).then(function (resp) {
        if (!resp || !resp.ok) return null;
        return resp.json().catch(function () { return {}; });
      }).catch(function () { return null; });
    } catch (_) { return Promise.resolve(null); }
  };

  console.info(NS.TAG + " content core loaded, tabId=" + NS.TAB_ID
      + ", plugin=" + NS.PLUGIN_SERVER
      + ", version=" + PLUGIN_VERSION);
})();