// background.js — Service Worker MV3 (v1.1)
'use strict';

/* ============================================================
   Говорилка TTS — фоновый воркер v1.1
   Два режима озвучки:
     • «🔈 Озвучить на сервере»   → POST /api/say     (играет сервер)
     • «🎧 Озвучить в браузере»   → POST /api/say/wav (играет offscreen.html)
   Плюс остановка: POST /api/stop + команда в offscreen.
   ============================================================ */

const DEFAULT_SETTINGS = {
  apiUrl: 'http://192.168.15.20:8086',
  voice: '',
  speed: 90
};

const MAX_TEXT_LENGTH = 4000;

const NOTIFICATION_ICON =
  'data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==';

const MENU_SAY_SERVER_ID  = 'govorilka-say-server';
const MENU_SAY_BROWSER_ID = 'govorilka-say-browser';
const MENU_STOP_ID        = 'govorilka-stop';

const OFFSCREEN_URL = 'offscreen.html';

/* ============================================================
   1. Контекстное меню
   ============================================================ */

function ensureMenus() {
  chrome.contextMenus.removeAll(() => {
    chrome.contextMenus.create({
      id: MENU_SAY_SERVER_ID,
      title: '🔈 Озвучить на сервере',
      contexts: ['selection']
    });
    chrome.contextMenus.create({
      id: MENU_SAY_BROWSER_ID,
      title: '🎧 Озвучить в браузере',
      contexts: ['selection']
    });
    chrome.contextMenus.create({
      id: MENU_STOP_ID,
      title: '⏹ Остановить озвучку',
      contexts: ['all']
    });
  });
}

chrome.runtime.onInstalled.addListener(ensureMenus);
chrome.runtime.onStartup.addListener(ensureMenus);

chrome.contextMenus.onClicked.addListener(async (info, _tab) => {
  try {
    if (info.menuItemId === MENU_SAY_SERVER_ID) {
      const text = (info.selectionText || '').trim();
      if (!text) return notify('warn', 'Пустой текст', 'Не удалось получить выделенный текст.');
      await sayText(text);
    } else if (info.menuItemId === MENU_SAY_BROWSER_ID) {
      const text = (info.selectionText || '').trim();
      if (!text) return notify('warn', 'Пустой текст', 'Не удалось получить выделенный текст.');
      await sayInBrowser(text);
    } else if (info.menuItemId === MENU_STOP_ID) {
      await stopSpeech();
    }
  } catch (e) {
    notify('err', 'Ошибка', e.message || String(e));
  }
});

/* ============================================================
   2. Настройки
   ============================================================ */

async function getSettings() {
  const stored = await chrome.storage.sync.get(DEFAULT_SETTINGS);
  return { ...DEFAULT_SETTINGS, ...stored };
}

function stripTrailingSlash(url) {
  return String(url || '').replace(/\/+$/, '');
}

/* ============================================================
   3. Уведомления
   ============================================================ */

function notify(level, title, message, opts) {
  opts = opts || {};
  const id = opts.id || ('govorilka-' + Date.now() + '-' + Math.random().toString(36).slice(2, 6));
  const ttl = opts.ttl != null ? opts.ttl : (level === 'err' ? 8000 : 4000);

  try {
    chrome.notifications.create(id, {
      type: 'basic',
      iconUrl: NOTIFICATION_ICON,
      title: title,
      message: String(message || '').slice(0, 250),
      priority: level === 'err' ? 2 : (level === 'progress' ? 0 : 1),
      silent: opts.silent !== false
    }, () => {
      if (ttl > 0) setTimeout(() => chrome.notifications.clear(id), ttl);
    });
  } catch (e) {
    console.warn('[Говорилка] notify error:', e);
  }
}

/* ============================================================
   4. Сеть — REST API Говорилки
   ============================================================ */

async function pingApi(apiUrl) {
  const res = await fetch(stripTrailingSlash(apiUrl) + '/api/ping', { cache: 'no-store' });
  if (!res.ok) throw new Error('HTTP ' + res.status);
  return res.json();
}

/* ============================================================
   5. Озвучка НА СЕРВЕРЕ (POST /api/say) — без изменений
   ============================================================ */

async function sayText(text) {
  const settings = await getSettings();
  const apiUrl = stripTrailingSlash(settings.apiUrl);

  let bodyText = String(text || '').trim();
  if (!bodyText) {
    notify('warn', 'Пустой текст', 'Нечего озвучивать.');
    return;
  }
  if (bodyText.length > MAX_TEXT_LENGTH) {
    bodyText = bodyText.slice(0, MAX_TEXT_LENGTH);
    notify('warn', 'Текст обрезан',
      `Длина превышает ${MAX_TEXT_LENGTH} символов. Отправлены первые ${MAX_TEXT_LENGTH}.`);
  }

  try {
    const ping = await pingApi(apiUrl);
    if (ping && ping.exeExists === false) {
      notify('err', 'Govorilka_cp.exe не найден',
        'Сервер отвечает, но exe-файл на сервере отсутствует.');
      return;
    }
  } catch (e) {
    notify('err', 'API недоступен',
      'Проверьте адрес API в настройках расширения. (' + (e.message || e) + ')');
    return;
  }

  const body = { text: bodyText, speed: Number(settings.speed) || 90 };
  if (settings.voice && settings.voice.trim()) body.voice = settings.voice.trim();

  const preview = bodyText.length > 60 ? bodyText.slice(0, 60) + '…' : bodyText;
  notify('info', 'Озвучиваю на сервере…', preview);

  try {
    const res = await fetch(apiUrl + '/api/say', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(body)
    });
    let payload = null;
    try { payload = await res.json(); } catch (_) {}
    if (!res.ok) {
      const msg = (payload && (payload.message || payload.error)) || ('HTTP ' + res.status);
      throw new Error(msg);
    }
    notify('ok', 'Готово (сервер)', 'Текст озвучен на сервере.');
  } catch (e) {
    notify('err', 'Ошибка озвучивания', e.message || String(e));
  }
}

/* ============================================================
   6. Озвучка В БРАУЗЕРЕ (POST /api/say/wav через offscreen)
   ============================================================ */

let creatingOffscreen = null;

async function hasOffscreenDocument() {
  if (chrome.runtime.getContexts) {
    const contexts = await chrome.runtime.getContexts({
      contextTypes: ['OFFSCREEN_DOCUMENT'],
      documentUrls: [chrome.runtime.getURL(OFFSCREEN_URL)]
    });
    return contexts.length > 0;
  }
  return false;
}

async function ensureOffscreen() {
  if (await hasOffscreenDocument()) return;
  if (creatingOffscreen) { await creatingOffscreen; return; }

  creatingOffscreen = chrome.offscreen.createDocument({
    url: OFFSCREEN_URL,
    reasons: ['AUDIO_PLAYBACK'],
    justification: 'Воспроизведение WAV-озвучки, полученной от REST API «Говорилка»'
  }).catch((err) => {
    // Chrome может бросить "Only a single offscreen document" при гонке
    if (!/single offscreen/i.test(String((err && err.message) || err))) throw err;
  }).finally(() => { creatingOffscreen = null; });

  await creatingOffscreen;
}

async function closeOffscreen() {
  if (!(await hasOffscreenDocument())) return;
  try { await chrome.offscreen.closeDocument(); } catch (_) {}
}

async function sayInBrowser(text) {
  const settings = await getSettings();
  const apiUrl = stripTrailingSlash(settings.apiUrl);

  let bodyText = String(text || '').trim();
  if (!bodyText) {
    notify('warn', 'Пустой текст', 'Нечего озвучивать.');
    return;
  }
  if (bodyText.length > MAX_TEXT_LENGTH) {
    bodyText = bodyText.slice(0, MAX_TEXT_LENGTH);
    notify('warn', 'Текст обрезан',
      `Длина превышает ${MAX_TEXT_LENGTH} символов. Отправлены первые ${MAX_TEXT_LENGTH}.`);
  }

  // Проверка API и наличия exe
  try {
    const ping = await pingApi(apiUrl);
    if (ping && ping.exeExists === false) {
      notify('err', 'Govorilka_cp.exe не найден',
        'Сервер отвечает, но exe-файл на сервере отсутствует.');
      return;
    }
  } catch (e) {
    notify('err', 'API недоступен',
      'Проверьте адрес API в настройках расширения. (' + (e.message || e) + ')');
    return;
  }

  await ensureOffscreen();

  const preview = bodyText.length > 60 ? bodyText.slice(0, 60) + '…' : bodyText;
  notify('info', 'Готовлю озвучку в браузере…', preview);

  // Отправляем команду в offscreen — работа идёт там, здесь только статус
  chrome.runtime.sendMessage({
    target: 'offscreen',
    type: 'play',
    payload: {
      text: bodyText,
      apiUrl: apiUrl,
      voice: (settings.voice || '').trim() || null,
      speed: Number(settings.speed) || 90
    }
  }).catch((e) => {
    notify('err', 'Не удалось передать в offscreen', String((e && e.message) || e));
  });
}

/* ============================================================
   7. Остановка (сервер + браузер)
   ============================================================ */

async function stopSpeech() {
  const settings = await getSettings();
  const apiUrl = stripTrailingSlash(settings.apiUrl);

  // 1. Серверная остановка
  let serverOk = true;
  try {
    const res = await fetch(apiUrl + '/api/stop', { method: 'POST' });
    if (!res.ok) serverOk = false;
  } catch (_) {
    serverOk = false;
  }

  // 2. Браузерная остановка через offscreen (если он есть)
  try {
    chrome.runtime.sendMessage({ target: 'offscreen', type: 'stop' }).catch(() => {});
  } catch (_) {}

  if (serverOk) {
    notify('warn', 'Остановлено', 'Команда остановки отправлена на сервер и в браузер.');
  } else {
    notify('warn', 'Остановлено (браузер)',
      'Сервер не ответил на /api/stop, но воспроизведение в браузере прервано.');
  }
}

/* ============================================================
   8. Обмен сообщениями с popup / options / offscreen
   ============================================================ */

chrome.runtime.onMessage.addListener((msg, _sender, sendResponse) => {
  // Сообщения из offscreen идут БЕЗ target и обрабатываются ниже.
  // Сообщения ДЛЯ offscreen имеют target: 'offscreen' — их доставит
  // сам Chrome, а здесь мы их пропускаем, чтобы не было цикла.
  if (msg && msg.target === 'offscreen') {
    return false;
  }

  (async () => {
    try {
      switch (msg && msg.type) {
        case 'ping': {
          const s = await getSettings();
          const data = await pingApi(s.apiUrl);
          sendResponse({ ok: true, data });
          break;
        }
        case 'stop': {
          await stopSpeech();
          sendResponse({ ok: true });
          break;
        }
        case 'say': {
          // msg.mode: 'server' | 'browser'; по умолчанию 'server' (обратная совместимость)
          const text = String((msg && msg.text) || '').trim();
          if (msg.mode === 'browser') {
            sayInBrowser(text).catch((e) =>
              notify('err', 'Ошибка озвучки в браузере', String((e && e.message) || e)));
          } else {
            sayText(text).catch((e) =>
              notify('err', 'Ошибка озвучки на сервере', String((e && e.message) || e)));
          }
          sendResponse({ ok: true });
          break;
        }
        case 'getSettings': {
          const s = await getSettings();
          sendResponse({ ok: true, data: s });
          break;
        }

        // ---------- прогресс от offscreen ----------
        case 'offscreen:progress': {
          const p = msg.payload || {};
          notify('progress', 'Озвучивание в браузере…',
            `[${p.index}/${p.total}] ${p.preview || ''}`,
            { id: 'govorilka-browser-progress', ttl: 0, silent: true });
          sendResponse({ ok: true });
          break;
        }
        case 'offscreen:done': {
          chrome.notifications.clear('govorilka-browser-progress', () => {});
          notify('ok', 'Готово (браузер)', 'Озвучка в браузере завершена.', { ttl: 4000 });
          closeOffscreen(); // offscreen больше не нужен
          sendResponse({ ok: true });
          break;
        }
        case 'offscreen:error': {
          chrome.notifications.clear('govorilka-browser-progress', () => {});
          notify('err', 'Ошибка в браузере',
            String((msg.payload && msg.payload.message) || 'Неизвестная ошибка'));
          closeOffscreen();
          sendResponse({ ok: true });
          break;
        }
        case 'offscreen:stopped': {
          chrome.notifications.clear('govorilka-browser-progress', () => {});
          sendResponse({ ok: true });
          break;
        }

        default:
          sendResponse({ ok: false, error: 'unknown message type' });
      }
    } catch (e) {
      sendResponse({ ok: false, error: e.message || String(e) });
    }
  })();
  return true; // важно: асинхронный ответ
});