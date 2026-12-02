// options.js — страница настроек расширения (v1.1)
'use strict';

const DEFAULTS = {
  apiUrl: 'http://192.168.15.20:8086',
  voice: '',
  speed: 90
};

const $apiUrl   = document.getElementById('apiUrl');
const $voice    = document.getElementById('voice');
const $speed    = document.getElementById('speed');
const $speedVal = document.getElementById('speed-val');
const $btnSave  = document.getElementById('btn-save');
const $btnDef   = document.getElementById('btn-default');
const $btnPing  = document.getElementById('btn-ping');
const $status   = document.getElementById('status');
const $statusDot = $status.querySelector('.dot');
const $statusText = $status.querySelector('.status-text');
const $toast    = document.getElementById('toast');

let toastTimer = null;

/* ---------- утилиты ---------- */

function stripSlash(u) { return String(u || '').replace(/\/+$/, ''); }

function showToast(msg, kind) {
  $toast.textContent = msg;
  $toast.className = 'toast show' + (kind ? ' ' + kind : '');
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => { $toast.className = 'toast'; }, 2500);
}

function setStatus(state, text) {
  $statusDot.className = 'dot ' + state;   // ok | err | wait
  $statusText.textContent = text;
}

/* ---------- загрузка / сохранение ---------- */

async function load() {
  const stored = await chrome.storage.sync.get(DEFAULTS);
  const s = { ...DEFAULTS, ...stored };
  $apiUrl.value   = s.apiUrl;
  $voice.value    = s.voice;
  $speed.value    = String(s.speed);
  $speedVal.textContent = String(s.speed);
}

async function save() {
  const s = {
    apiUrl: stripSlash($apiUrl.value.trim()) || DEFAULTS.apiUrl,
    voice:  $voice.value.trim(),
    speed:  Number($speed.value) || DEFAULTS.speed
  };
  await chrome.storage.sync.set(s);
  $apiUrl.value = s.apiUrl;                     // нормализация в UI
  showToast('Настройки сохранены', 'ok');
}

/* ---------- проверка связи ---------- */

async function ping() {
  const apiUrl = stripSlash($apiUrl.value.trim());
  if (!apiUrl) { setStatus('err', 'укажите адрес API'); return; }

  setStatus('wait', 'проверка…');
  try {
    const res = await fetch(apiUrl + '/api/ping', { cache: 'no-store' });
    if (!res.ok) throw new Error('HTTP ' + res.status);
    const data = await res.json();

    if (data && data.exeExists === false) {
      // Критично: без exe не работает ни серверная, ни браузерная озвучка
      setStatus('err', 'exe не найден на сервере');
      return;
    }

    // Дополнительно — мягкая проверка /api/say/wav (для режима «в браузере»).
    // Если endpoint отсутствует — предупреждаем, но не блокируем серверный режим.
    let wavOk = true;
    try {
      const probe = await fetch(apiUrl + '/api/say/wav', {
        method: 'OPTIONS',
        cache: 'no-store'
      });
      // Любой HTTP-статус означает, что endpoint существует (404 — нет).
      if (probe.status === 404) wavOk = false;
    } catch (_) { wavOk = false; }

    if (wavOk) setStatus('ok', 'онлайн');
    else       setStatus('wait', 'онлайн, но /api/say/wav недоступен');

  } catch (e) {
    setStatus('err', 'недоступен');
  }
}

/* ---------- сброс ---------- */

async function resetDefaults() {
  await chrome.storage.sync.set(DEFAULTS);
  $apiUrl.value   = DEFAULTS.apiUrl;
  $voice.value    = DEFAULTS.voice;
  $speed.value    = String(DEFAULTS.speed);
  $speedVal.textContent = String(DEFAULTS.speed);
  showToast('Сброшено по умолчанию', 'ok');
  ping();
}

/* ---------- события ---------- */

$speed.addEventListener('input', () => {
  $speedVal.textContent = $speed.value;
});

$btnSave.addEventListener('click', save);
$btnDef.addEventListener('click', resetDefaults);
$btnPing.addEventListener('click', ping);
$status.addEventListener('click', ping);

// Ctrl+S / Cmd+S — сохранить
document.addEventListener('keydown', (e) => {
  if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === 's') {
    e.preventDefault();
    save();
  }
});

/* ---------- инициализация ---------- */

load().then(ping);