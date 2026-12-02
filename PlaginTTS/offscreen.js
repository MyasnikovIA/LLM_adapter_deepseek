// offscreen.js — воспроизведение WAV-озвучки в фоне (v1.2)
'use strict';

/* ============================================================
   Роль offscreen-документа (v1.2 — без разбивки по предложениям):
     1. Получить от background.js { type:'play', payload:{text,apiUrl,voice,speed} }
     2. Отправить ВЕСЬ текст одним POST на apiUrl/api/say/wav
     3. Получить один WAV-blob → проиграть через HTMLAudioElement
     4. Отправить offscreen:done / offscreen:error / offscreen:stopped
   ============================================================ */

let current = null;  // активная сессия { stopped, controller, audio, audioUrl }

/* ============================================================
   1. Приём сообщений от background.js
   ============================================================ */

chrome.runtime.onMessage.addListener((msg, _sender, sendResponse) => {
  // В offscreen приходят только сообщения с target: 'offscreen'
  if (!msg || msg.target !== 'offscreen') return false;

  if (msg.type === 'play') {
    startPlayback(msg.payload || {});
    sendResponse({ ok: true });
    return false;
  }

  if (msg.type === 'stop') {
    stopPlayback();
    sendResponse({ ok: true });
    return false;
  }

  sendResponse({ ok: false, error: 'unknown type' });
  return false;
});

/* ============================================================
   2. Отправка сообщений в background.js
   (без target — их примет background, потому что его слушатель
    фильтрует по msg.target === 'offscreen' и пропускает без target)
   ============================================================ */

function post(type, payload) {
  try {
    chrome.runtime.sendMessage({ type, payload }).catch(() => {});
  } catch (_) { /* канал мог закрыться между вызовами */ }
}

/* ============================================================
   3. Основной сценарий воспроизведения (один запрос — один WAV)
   ============================================================ */

async function startPlayback(payload) {
  // Если что-то играет — сначала остановим
  stopPlayback();

  const text = String(payload.text || '').trim();
  if (!text) {
    post('offscreen:error', { message: 'Пустой текст' });
    return;
  }

  const session = {
    stopped: false,
    controller: null,   // текущий AbortController
    audio: null,        // текущий HTMLAudioElement
    audioUrl: null      // текущий objectURL (нужно revoke)
  };
  current = session;

  // Прогресс «[1/1]» — теперь у нас ровно один запрос
  post('offscreen:progress', {
    index: 1,
    total: 1,
    preview: text.length > 60 ? text.slice(0, 60) + '…' : text
  });

  try {
    // --- один запрос WAV на весь текст ---
    const controller = new AbortController();
    session.controller = controller;

    const body = { text: text, speed: Number(payload.speed) || 90 };
    if (payload.voice) body.voice = payload.voice;

    let res;
    try {
      res = await fetch(payload.apiUrl + '/api/say/wav', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(body),
        signal: controller.signal
      });
    } catch (e) {
      if (e.name === 'AbortError' || session.stopped) {
        post('offscreen:stopped', {});
        return;   // finally всё равно выполнит cleanup()
      }
      throw e;
    } finally {
      session.controller = null;
    }

    if (session.stopped) {
      post('offscreen:stopped', {});
      return;
    }

    if (!res.ok) {
      let err = 'HTTP ' + res.status;
      try { const j = await res.json(); if (j.message) err = j.message; } catch (_) {}
      throw new Error(err);
    }

    // --- blob → objectURL ---
    const blob = await res.blob();
    if (session.stopped) {
      post('offscreen:stopped', {});
      return;
    }

    if (session.audioUrl) {
      try { URL.revokeObjectURL(session.audioUrl); } catch (_) {}
    }
    session.audioUrl = URL.createObjectURL(blob);

    // --- воспроизведение целиком ---
    await playOne(session.audioUrl, session);

    if (session.stopped) post('offscreen:stopped', {});
    else                 post('offscreen:done', {});

  } catch (e) {
    if (session.stopped) post('offscreen:stopped', {});
    else                 post('offscreen:error', { message: e.message || String(e) });
  } finally {
    cleanup(session);
  }
}

/* ============================================================
   4. Воспроизведение одного WAV-файла
   ============================================================ */

function playOne(url, session) {
  return new Promise((resolve, reject) => {
    const audio = new Audio();
    session.audio = audio;
    audio.src = url;

    audio.onended = () => resolve();
    audio.onerror = () => reject(new Error('Ошибка воспроизведения WAV'));

    const p = audio.play();
    if (p && typeof p.catch === 'function') {
      p.catch(err => {
        reject(new Error('Автовоспроизведение заблокировано: ' + (err.message || err)));
      });
    }
  });
}

/* ============================================================
   5. Остановка
   ============================================================ */

function stopPlayback() {
  if (!current) return;
  const s = current;
  s.stopped = true;

  // Прерываем fetch
  if (s.controller) {
    try { s.controller.abort(); } catch (_) {}
    s.controller = null;
  }

  // Останавливаем audio и разблокируем ожидающий Promise
  if (s.audio) {
    try {
      s.audio.pause();
      s.audio.currentTime = 0;
      if (typeof s.audio.onended === 'function') s.audio.onended();
    } catch (_) {}
  }

  // current НЕ обнуляем — это сделает cleanup() в finally startPlayback()
}

/* ============================================================
   6. Очистка ресурсов
   ============================================================ */

function cleanup(session) {
  if (session.audio) {
    try {
      session.audio.pause();
      session.audio.removeAttribute('src');
      session.audio.load();
    } catch (_) {}
    session.audio = null;
  }
  if (session.audioUrl) {
    try { URL.revokeObjectURL(session.audioUrl); } catch (_) {}
    session.audioUrl = null;
  }
  if (current === session) current = null;
}