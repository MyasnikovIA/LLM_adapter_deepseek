// offscreen.js — воспроизведение WAV-озвучки в фоне
'use strict';

/* ============================================================
   Роль offscreen-документа:
     1. Получить от background.js { type:'play', payload:{text,apiUrl,voice,speed} }
     2. Разбить текст на предложения
     3. Для каждого предложения:
        a) fetch POST apiUrl/api/say/wav  → WAV-blob
        b) new Audio() → play() → ждать onended
        c) отправить offscreen:progress в background
     4. По завершении: offscreen:done
        При ошибке:    offscreen:error
        При stop:      offscreen:stopped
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
   3. Основной сценарий воспроизведения
   ============================================================ */

async function startPlayback(payload) {
  // Если что-то играет — сначала остановим
  stopPlayback();

  const text = String(payload.text || '').trim();
  if (!text) {
    post('offscreen:error', { message: 'Пустой текст' });
    return;
  }

  // Разбиваем так же, как index.html (playInBrowser), чтобы поведение
  // браузерной озвучки в панели и в расширении было идентичным.
  const sentences = text.match(/[^.!?\n]+[.!?]*/g)
    .map(s => s.trim())
    .filter(s => s.length > 0);

  if (sentences.length === 0) {
    post('offscreen:error', { message: 'Не удалось разбить текст на предложения' });
    return;
  }

  const session = {
    stopped: false,
    controller: null,   // текущий AbortController
    audio: null,        // текущий HTMLAudioElement
    audioUrl: null      // текущий objectURL (нужно revoke)
  };
  current = session;

  try {
    for (let i = 0; i < sentences.length; i++) {
      if (session.stopped) break;

      const sentence = sentences[i];
      post('offscreen:progress', {
        index: i + 1,
        total: sentences.length,
        preview: sentence.length > 60 ? sentence.slice(0, 60) + '…' : sentence
      });

      // --- запрос WAV ---
      const controller = new AbortController();
      session.controller = controller;

      const body = { text: sentence, speed: Number(payload.speed) || 90 };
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
        if (e.name === 'AbortError' || session.stopped) break;
        throw e;
      } finally {
        session.controller = null;
      }

      if (session.stopped) break;

      if (!res.ok) {
        let err = 'HTTP ' + res.status;
        try { const j = await res.json(); if (j.message) err = j.message; } catch (_) {}
        throw new Error(err);
      }

      // --- blob → objectURL ---
      const blob = await res.blob();
      if (session.stopped) break;

      if (session.audioUrl) {
        try { URL.revokeObjectURL(session.audioUrl); } catch (_) {}
      }
      session.audioUrl = URL.createObjectURL(blob);

      // --- воспроизведение ---
      await playOne(session.audioUrl, session);
    }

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