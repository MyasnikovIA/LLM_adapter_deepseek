// background.js — Service Worker MV3
'use strict';

/* ============================================================
   Говорилка TTS — фоновый воркер
   - создаёт контекстное меню для выделенного текста
   - отправляет POST /api/say (озвучка на сервере, не в браузере)
   - уведомления о статусе
   ============================================================ */

const DEFAULT_SETTINGS = {
  apiUrl: 'http://192.168.15.20:8086',
  voice: '',      // пусто => серверный голос по умолчанию (irina)
  speed: 90
};

const MAX_TEXT_LENGTH = 4000;

// Минимальная PNG-иконка (base64) для chrome.notifications.
// При желании замените на свой файл images/icon48.png.
const NOTIFICATION_ICON =
  'data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==';

const MENU_SAY_ID  = 'govorilka-say';
const MENU_STOP_ID = 'govorilka-stop';

/* ============================================================
   1. Контекстное меню
   ============================================================ */

function ensureMenus() {
  chrome.contextMenus.removeAll(() => {
    chrome.contextMenus.create({
      id: MENU_SAY_ID,
      title: '🔊 Озвучить выделенный текст',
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
  if (info.menuItemId === MENU_SAY_ID) {
    const text = (info.selectionText || '').trim();
    if (!text) {
      notify('warn', 'Пустой текст', 'Не удалось получить выделенный текст.');
      return;
    }
    await sayText(text);
  } else if (info.menuItemId === MENU_STOP_ID) {
    await stopSpeech();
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

function notify(level, title, message) {
  const id = 'govorilka-' + Date.now() + '-' + Math.random().toString(36).slice(2, 6);
  try {
    chrome.notifications.create(id, {
      type: 'basic',
      iconUrl: NOTIFICATION_ICON,
      title: title,
      message: String(message || '').slice(0, 250),
      priority: level === 'err' ? 2 : 1
    }, () => {
      // авто-скрытие, чтобы не засорять центр уведомлений
      const ttl = level === 'err' ? 8000 : 4000;
      setTimeout(() => chrome.notifications.clear(id), ttl);
    });
  } catch (e) {
    // notifications может быть недоступен (например, в некоторых сборках) — тихо игнорируем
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

async function sayText(text) {
  const settings = await getSettings();
  const apiUrl = stripTrailingSlash(settings.apiUrl);

  // Обрезка длинного текста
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

  // Быстрая проверка доступности API и наличия exe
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

  // Тело запроса
  const body = {
    text: bodyText,
    speed: Number(settings.speed) || 90
  };
  if (settings.voice && settings.voice.trim()) {
    body.voice = settings.voice.trim();
  }

  const preview = bodyText.length > 60 ? bodyText.slice(0, 60) + '…' : bodyText;
  notify('info', 'Озвучиваю на сервере…', preview);

  try {
    const res = await fetch(apiUrl + '/api/say', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(body)
    });

    let payload = null;
    try { payload = await res.json(); } catch (_) { /* ignore */ }

    if (!res.ok) {
      const msg = (payload && (payload.message || payload.error)) || ('HTTP ' + res.status);
      throw new Error(msg);
    }

    notify('ok', 'Готово', 'Текст озвучен на сервере.');
  } catch (e) {
    notify('err', 'Ошибка озвучивания', e.message || String(e));
  }
}

async function stopSpeech() {
  const settings = await getSettings();
  const apiUrl = stripTrailingSlash(settings.apiUrl);
  try {
    const res = await fetch(apiUrl + '/api/stop', { method: 'POST' });
    if (!res.ok) throw new Error('HTTP ' + res.status);
    notify('warn', 'Остановлено', 'Команда остановки отправлена на сервер.');
  } catch (e) {
    notify('err', 'Не удалось остановить', e.message || String(e));
  }
}

/* ============================================================
   5. Обмен сообщениями с popup / options
   ============================================================ */

chrome.runtime.onMessage.addListener((msg, _sender, sendResponse) => {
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
          // fire-and-forget — не блокируем popup
          sayText(String((msg && msg.text) || '').trim()).catch(() => {});
          sendResponse({ ok: true });
          break;
        }
        case 'getSettings': {
          const s = await getSettings();
          sendResponse({ ok: true, data: s });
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