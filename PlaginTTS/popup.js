// popup.js — мини-панель расширения
'use strict';

const $status     = document.getElementById('status');
const $statusDot  = $status.querySelector('.dot');
const $statusText = $status.querySelector('.status-text');
const $preview    = document.getElementById('preview');
const $btnSay     = document.getElementById('btn-say');
const $btnStop    = document.getElementById('btn-stop');
const $btnOptions = document.getElementById('btn-options');
const $linkHelp   = document.getElementById('link-help');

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

function renderPreview(text) {
  if (!text) {
    $preview.className = 'preview empty';
    $preview.textContent = 'Выделите текст на странице и нажмите «Озвучить».';
    $btnSay.disabled = true;
    return;
  }
  const short = text.length > 280 ? text.slice(0, 280) + '…' : text;
  $preview.className = 'preview';
  $preview.innerHTML = '<b>Выделено (' + text.length + ' симв.):</b><br>' + escapeHtml(short);
  $btnSay.disabled = !apiReachable;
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
      $btnSay.disabled = true;
      return;
    }
    const data = resp.data || {};
    if (data.exeExists === false) {
      apiReachable = false;
      setStatus('err', 'exe не найден');
      $btnSay.disabled = true;
    } else {
      apiReachable = true;
      setStatus('ok', 'онлайн');
      $btnSay.disabled = !selectedText;
    }
  });
}

/* ============================================================
   Получение выделения с активной вкладки
   ============================================================ */

async function loadSelection() {
  try {
    const [tab] = await chrome.tabs.query({ active: true, currentWindow: true });
    if (!tab || !tab.id) return '';

    // chrome.scripting требует разрешения "scripting" + host_permissions,
    // поэтому используем безопасный трюк: executeScript через chrome.scripting
    // в MV3 доступен только при наличии permission.
    // Чтобы не запрашивать лишних прав — используем content script через
    // chrome.tabs.sendMessage, но его нет. Тогда получаем через scripting API,
    // объявленный в manifest (см. примечание ниже).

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
    // На служебных страницах chrome://, chrome-extension:// и т.п.
    // выполнение скрипта запрещено — просто вернём пусто.
    console.warn('[Говорилка] selection error:', e);
    return '';
  }
}

/* ============================================================
   Обработчики
   ============================================================ */

$btnSay.addEventListener('click', () => {
  if (!selectedText) return;
  chrome.runtime.sendMessage({ type: 'say', text: selectedText }, (resp) => {
    // окно можно сразу закрывать — озвучка идёт в фоне
    window.close();
  });
});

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