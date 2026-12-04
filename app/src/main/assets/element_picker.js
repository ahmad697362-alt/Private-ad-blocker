/**
 * Saaf Element Picker
 *
 * This script only does the page side of "Hide element": it highlights the tapped element and
 * reports it to the app. The buttons (Hide / Wider / Narrower / Cancel) are native Android
 * buttons in the app, so they are always visible, whatever the page looks like.
 *
 * Page -> app (window.blockadsPickerProxy):
 *   onSelectionChanged(selector, matches, canWider, canNarrower)
 *   onPickerCompleted(selector, domain)
 *   onPickerDismissed()
 * App -> page (window.__blockadsPicker__):
 *   wider(), narrower(), hide(), cancel()
 *
 * Taps on the page select an element instead of following links. Scrolling still works, so an
 * element further down the page can be reached.
 */
(function () {
  'use strict';

  if (window.__blockadsPickerActive__) return;
  window.__blockadsPickerActive__ = true;

  var active = true;
  var state = {
    selected: null,
    selector: '',
    history: [],
  };
  var highlight = null;

  /* ── Helpers ────────────────────────────────────────────────────────────── */
  function getRoot() {
    return document.body || document.documentElement;
  }

  function validIdent(s) {
    return typeof s === 'string' && /^[a-zA-Z][\w\-]*$/.test(s);
  }

  function countMatches(sel) {
    try {
      return document.querySelectorAll(sel).length;
    } catch (e) {
      return -1;
    }
  }

  function isRoot(el) {
    return !el || el === document.body || el === document.documentElement;
  }

  function tagOf(el) {
    var t = el.tagName.toLowerCase();
    return validIdent(t) ? t : '*';
  }

  /** Full path from the nearest id (or from the page) down to the element; unique when possible. */
  function pathSelector(el) {
    var parts = [];
    var cur = el;
    var depth = 0;
    while (!isRoot(cur) && depth < 8) {
      if (cur.id && validIdent(cur.id)) {
        parts.unshift('#' + cur.id);
        break;
      }
      var parent = cur.parentElement;
      var idx = parent ? Array.prototype.indexOf.call(parent.children, cur) + 1 : 1;
      parts.unshift(tagOf(cur) + ':nth-child(' + idx + ')');
      if (countMatches(parts.join(' > ')) === 1) break;
      cur = parent;
      depth++;
    }
    return parts.join(' > ');
  }

  /** Stable, concise CSS selector */
  function generateSelector(el) {
    if (isRoot(el)) return '';
    if (validIdent(el.id)) return '#' + el.id;

    var tag = tagOf(el);
    var validClasses = [];
    for (var i = 0; i < el.classList.length; i++) {
      var c = el.classList[i];
      if (validIdent(c) && c.indexOf('__blockads') !== 0) {
        validClasses.push('.' + c);
      }
    }

    if (validClasses.length > 0 && validClasses.length <= 3) {
      var classSel = tag + validClasses.join('');
      var n = countMatches(classSel);
      if (n >= 1 && n <= 6) return classSel;
    }

    return pathSelector(el);
  }

  /* ── Visual Highlight ───────────────────────────────────────────────────── */
  function ensureHighlight() {
    if (highlight) return;
    highlight = document.createElement('div');
    highlight.id = '__blockads_highlight__';
    Object.assign(highlight.style, {
      position: 'fixed',
      zIndex: '2147483646',
      pointerEvents: 'none',
      border: '3px solid #6366F1',
      background: 'rgba(99, 102, 241, 0.28)',
      borderRadius: '4px',
      boxSizing: 'border-box',
      display: 'none',
      boxShadow: '0 0 0 1px rgba(255,255,255,0.6), inset 0 0 12px rgba(99,102,241,0.35)',
    });
    getRoot().appendChild(highlight);
  }

  function updateHighlight(el) {
    if (!el) {
      if (highlight) highlight.style.display = 'none';
      return;
    }
    ensureHighlight();
    var r = el.getBoundingClientRect();
    Object.assign(highlight.style, {
      display: 'block',
      top: r.top + 'px',
      left: r.left + 'px',
      width: r.width + 'px',
      height: r.height + 'px',
    });
  }

  /* ── Reporting to the app ───────────────────────────────────────────────── */
  function canGoParent() {
    if (!state.selected) return false;
    var p = state.selected.parentElement;
    return !isRoot(p);
  }

  function notifySelection() {
    var proxy = window.blockadsPickerProxy;
    if (!proxy || !proxy.onSelectionChanged) return;
    var sel = '';
    var n = 0;
    var wider = false;
    var narrower = false;
    if (state.selected) {
      sel = state.selector;
      n = countMatches(sel);
      if (n < 0) n = 0;
      wider = canGoParent();
      narrower = state.history.length > 0;
    }
    try {
      proxy.onSelectionChanged(sel, n, wider, narrower);
    } catch (e) {}
  }

  function setSelected(el) {
    state.selected = el;
    state.selector = el ? (generateSelector(el) || el.tagName.toLowerCase()) : '';
    updateHighlight(el);
    notifySelection();
  }

  /* ── Selection Logic ────────────────────────────────────────────────────── */
  function selectElement(el) {
    if (isRoot(el)) return;
    state.history = [];
    setSelected(el);
  }

  function goParent() {
    if (!active || !canGoParent()) return;
    state.history.push(state.selected);
    setSelected(state.selected.parentElement);
  }

  function goChild() {
    if (!active) return;
    var prev = state.history.pop();
    if (prev) setSelected(prev);
  }

  /* ── Event Interception (capture phase, on window = first to run) ───────── */
  // Touch / pointer / mouse events are hidden from the page but NOT cancelled, so scrolling works.
  function swallow(e) {
    e.stopPropagation();
    e.stopImmediatePropagation();
  }

  // A tap ends in a click: that is what selects the element and stops links from opening.
  function onClick(e) {
    e.preventDefault();
    swallow(e);
    var t = e.target;
    if (t && t.nodeType === 1 && !isRoot(t) && t !== highlight) selectElement(t);
  }

  function onContextMenu(e) {
    e.preventDefault();
    swallow(e);
  }

  var passiveCapture = { capture: true, passive: true };
  var activeCapture = { capture: true, passive: false };
  var swallowed = ['touchstart', 'touchend', 'pointerdown', 'pointerup', 'mousedown', 'mouseup', 'dblclick', 'auxclick'];

  swallowed.forEach(function (name) {
    window.addEventListener(name, swallow, passiveCapture);
  });
  window.addEventListener('click', onClick, activeCapture);
  window.addEventListener('contextmenu', onContextMenu, activeCapture);

  function onScrollOrResize() {
    if (state.selected) updateHighlight(state.selected);
  }
  // Capture = also catches scrolling inside inner containers (single-page sites such as YouTube).
  window.addEventListener('scroll', onScrollOrResize, passiveCapture);
  window.addEventListener('resize', onScrollOrResize);

  /* ── Confirm / Cancel ───────────────────────────────────────────────────── */
  function confirmBlock() {
    if (!active || !state.selected) return;
    var selector = state.selector;
    if (!selector) { cancel(); return; }
    var target = state.selected;
    var domain = window.location.hostname || '';

    // Instant local visual feedback
    try {
      target.style.transition = 'opacity 0.25s ease, transform 0.25s ease';
      target.style.opacity = '0';
      target.style.transform = 'scale(0.95)';
      setTimeout(function () {
        try { target.style.setProperty('display', 'none', 'important'); } catch (e) {}
      }, 260);
    } catch (e) {}

    cleanup();

    try {
      if (window.blockadsPickerProxy && window.blockadsPickerProxy.onPickerCompleted) {
        window.blockadsPickerProxy.onPickerCompleted(selector, domain);
      }
    } catch (e) {
      console.error('[Saaf] onPickerCompleted error', e);
    }
  }

  function cancel() {
    if (!active) return;
    cleanup();
    try {
      if (window.blockadsPickerProxy && window.blockadsPickerProxy.onPickerDismissed) {
        window.blockadsPickerProxy.onPickerDismissed();
      }
    } catch (e) {}
  }

  /* ── Cleanup ─────────────────────────────────────────────────────────────── */
  function cleanup() {
    active = false;
    window.__blockadsPickerActive__ = false;

    swallowed.forEach(function (name) {
      window.removeEventListener(name, swallow, passiveCapture);
    });
    window.removeEventListener('click', onClick, activeCapture);
    window.removeEventListener('contextmenu', onContextMenu, activeCapture);
    window.removeEventListener('scroll', onScrollOrResize, passiveCapture);
    window.removeEventListener('resize', onScrollOrResize);

    if (highlight && highlight.parentNode) highlight.parentNode.removeChild(highlight);
    highlight = null;
    state.selected = null;
    state.selector = '';
    state.history = [];
  }

  window.__blockadsPicker__ = {
    wider: goParent,
    narrower: goChild,
    hide: confirmBlock,
    cancel: cancel,
  };
  window.__blockadsPickerCancel__ = cancel;

  // Tell the app the picker is ready (nothing selected yet).
  notifySelection();
})();
