// popup.js — мини-панель расширения (v1.1)
'use strict';

const $status       = document.getElementById('status');
const $statusDot    = $status.querySelector('.dot');
const $statusText   = $status.querySelector('.status-text');
const $preview      = document.getElementById('preview');
const $btnSayServer = document.getElementById('btn-say-server');
const $btnSayBrowser= document.getElementById('btn-say-browser');
const $btnStop      = document.getElementById('btn-stop');
const $btnOptions   = document.getElementById('btn-options');
const $linkHelp     = document.getElementById('link-help');

let selectedText = '';
let apiReachable = false;

/* ============================================================
   Утилиты
   ============================================================ */

function setStatus(state, text) {
  $statusDot.className = 'dot ' + state;
  $statusText.textContent = text;
}

function escapeHtml(s) {
  return String(s).replace(/[&<>"']/g,
    c => ({ '&':'&amp;', '<':'&lt;', '>':'&gt;', '"':'&quot;', "'":'&#39;' }[c]));
}

function updateButtons() {
  const canSay = apiReachable && selectedText.length > 0;
  $btnSayServer.disabled  = !canSay;
  $btnSayBrowser.disabled = !canSay;
}

function renderPreview(text) {
  if (!text) {
    $preview.className = 'preview empty';
    $preview.textContent = 'Выделите текст на странице и выберите режим озвучки.';
    updateButtons();
    return;
  }
  const short = text.length > 280 ? text.slice(0, 280) + '…' : text;
  $preview.className = 'preview';
  $preview.innerHTML = '<b>Выделено (' + text.length + ' симв.):</b><br>' + escapeHtml(short);
  updateButtons();
}

/* ============================================================
   Проверка API (через background.js)
   ============================================================ */

function ping() {
  setStatus('wait', 'проверка…');
  chrome.runtime.sendMessage({ type: 'ping' }, (resp) => {
    if (chrome.runtime.lastError || !resp || !resp.ok) {
      apiReachable = false;
      setStatus('err', 'недоступен');
      updateButtons();
      return;
    }
    const data = resp.data || {};
    if (data.exeExists === false) {
      apiReachable = false;
      setStatus('err', 'exe не найден');
    } else {
      apiReachable = true;
      setStatus('ok', 'онлайн');
    }
    updateButtons();
  });
}

/* ============================================================
   Получение выделения с активной вкладки
   ============================================================ */

async function loadSelection() {
  try {
    const [tab] = await chrome.tabs.query({ active: true, currentWindow: true });
    if (!tab || !tab.id) return '';

    const results = await chrome.scripting.executeScript({
      target: { tabId: tab.id },
      func: () => {
        const el = document.activeElement;
        if (el && (el.tagName === 'INPUT' || el.tagName === 'TEXTAREA')) {
          try {
            const s = el.value.substring(el.selectionStart, el.selectionEnd);
            if (s && s.trim()) return s;
          } catch (_) { /* ignore */ }
        }
        return String(window.getSelection() || '');
      }
    });
    const text = (results && results[0] && results[0].result) || '';
    return text.trim();
  } catch (e) {
    // chrome://, chrome-extension://, PDF viewer, Web Store — scripting запрещён
    console.warn('[Говорилка] selection error:', e);
    return '';
  }
}

/* ============================================================
   Обработчики
   ============================================================ */

// 🔈 Озвучка на сервере
$btnSayServer.addEventListener('click', () => {
  if (!selectedText) return;
  chrome.runtime.sendMessage({ type: 'say', mode: 'server', text: selectedText }, () => {
    window.close(); // не ждём — озвучка идёт в фоне
  });
});

// 🎧 Озвучка в браузере
$btnSayBrowser.addEventListener('click', () => {
  if (!selectedText) return;
  chrome.runtime.sendMessage({ type: 'say', mode: 'browser', text: selectedText }, () => {
    window.close();
  });
});

// ⏹ Остановить (сервер + браузер)
$btnStop.addEventListener('click', () => {
  chrome.runtime.sendMessage({ type: 'stop' }, () => {
    window.close();
  });
});

$btnOptions.addEventListener('click', () => {
  chrome.runtime.openOptionsPage();
});

$linkHelp.addEventListener('click', (e) => {
  e.preventDefault();
  chrome.runtime.openOptionsPage();
});

$status.addEventListener('click', ping);

/* ============================================================
   Инициализация
   ============================================================ */

(async function init() {
  selectedText = await loadSelection();
  renderPreview(selectedText);
  ping();
})();