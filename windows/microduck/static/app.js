"use strict";

// Microduck v4.0 Strict-CSP Frontend Controller (zero inline JS, zero inline on*= handlers)
const _csrfMeta = document.querySelector('meta[name="microduck-csrf"]');
const TOKEN = _csrfMeta ? _csrfMeta.content : "";

const NETWORK_PROVIDERS = ["local_lan", "gemini", "openai", "anthropic", "openrouter", "groq", "mistral"];
const SUPPORTED_LANGS = ["de", "en", "fr", "es", "zh"];
const LANG_META = {
  de: { flag: "🇩🇪", native: "Deutsch", short: "DE" },
  en: { flag: "🇬🇧", native: "English", short: "EN" },
  fr: { flag: "🇫🇷", native: "Français", short: "FR" },
  es: { flag: "🇪🇸", native: "Español", short: "ES" },
  zh: { flag: "🇨🇳", native: "中文", short: "ZH" }
};

let LAST_STATUS = null;
let CURRENT_THEME = (function () {
  try { return localStorage.getItem("microduck_theme") || "memphis"; } catch { return "memphis"; }
})();
let COLOR_SCHEME = (function () {
  try { return localStorage.getItem("microduck_color_scheme") || "system"; } catch { return "system"; }
})();
let APP_LANG = "de";
let I18N_STRINGS = {};
let HELP_KB = { chapters: [], troubleshooting: [] };
let HELP_ACTIVE_TAB = "guides";
let I18N_LOADED_LANG = "";
let SERVER_OFFLINE = false;
let LAST_OFFLINE_TOAST_MS = 0;
let TOAST_TIMER = null;
let TOAST_ACTION_FN = null;
let ONB_AUTO_SHOWN = false;
let ONB_STEP = 0;
let QR_STREAM = null;

// v3.0 / v4.0 state
let V3_CONTROLLER_SPEC = null;
let V3_PAD_LAYOUT = "nintendo_pro";
let V3_PAD_MODE = "move";
let V3_PAD_BINDINGS = {};
let V3_INSTALLED_SKILLS = [];
let V3_SKILL_SUBTAB = "discover";
let V3_CURRENT_DETAIL = null;
let CATALOG_BY_REPO = new Map();
let V3_SETTINGS_BUNDLE = null;
let V3_ACTIVE_SETTINGS_SEC = "attention";
let LOCAL_MODELS_POLL_TIMER = null;
let LOCAL_MODELS_WAS_DOWNLOADING = false;
let V3_SEQ_DRAFT = [
  { action: "head_tilt", duration_s: 1.2, label_de: "Kopf nachdenklich schief" },
  { action: "nod", duration_s: 1.0, label_de: "Weise nicken" },
  { action: "quack", duration_s: 0.7, label_de: "Zustimmendes Quak" }
];

const EXPERT_KEYS = new Set([
  "follow.search_hz", "follow.track_hz", "follow.memory_ms", "follow.max_range_m",
  "app.face_gaze_smoothing", "app.face_gaze_deadzone", "app.face_gaze_max_speed",
  "pad_imu_head_control.gain", "pad_drive.vx_max", "pad_drive.vyaw_max"
]);

const INLINE_SETTINGS_IDS = ["v3_connect", "v3_providers", "v3_safety", "v3_diag"];
const EXTRA_SETTINGS_SECTIONS = [
  { id: "v3_connect", title_de: "9 · Verbindung, WLAN & QR" },
  { id: "v3_providers", title_de: "10 · 8-Provider KI-Hub & Routing" },
  { id: "v3_safety", title_de: "11 · Sicherheit, Sensoren & Priorität" },
  { id: "v3_diag", title_de: "12 · SSH Audio-Bridge, Sync & Diagnose" }
];

// Light-dismiss fallback for browsers without native dialog closedby
if (typeof HTMLDialogElement !== "undefined" && !("closedBy" in HTMLDialogElement.prototype)) {
  const outside = (e, dlg) => {
    const r = dlg.getBoundingClientRect();
    return e.clientX < r.left || e.clientX > r.right || e.clientY < r.top || e.clientY > r.bottom;
  };
  for (const dlg of document.querySelectorAll('dialog[closedby="any"]')) {
    let pressedOut = false;
    dlg.addEventListener("pointerdown", e => { pressedOut = outside(e, dlg); });
    dlg.addEventListener("pointerup", e => { if (pressedOut && outside(e, dlg)) dlg.close(); });
  }
}

function showSettingTip(btn, tipId) {
  try {
    const tip = document.getElementById(tipId);
    if (!tip || !btn) return;
    tip.showPopover();
    const r = btn.getBoundingClientRect();
    const tw = Math.min(340, tip.offsetWidth || 300);
    const th = tip.offsetHeight || 84;
    const left = Math.max(12, Math.min(window.innerWidth - tw - 12, r.left - 12));
    const top = (r.top - th - 8 >= 80) ? (r.top - th - 8) : Math.min(window.innerHeight - th - 12, r.bottom + 8);
    tip.style.left = `${Math.round(left)}px`;
    tip.style.top = `${Math.round(top)}px`;
  } catch {}
}
function hideSettingTip(tipId) {
  try { document.getElementById(tipId)?.hidePopover(); } catch {}
}
function toggleSettingTip(btn, tipId) {
  try {
    const tip = document.getElementById(tipId);
    if (!tip) return;
    if (tip.matches(":popover-open")) hideSettingTip(tipId);
    else showSettingTip(btn, tipId);
  } catch {}
}

(function initPopoverHintFallback() {
  try {
    const probe = document.createElement("div");
    probe.popover = "hint";
    if (probe.popover !== "hint") {
      document.addEventListener("beforetoggle", (ev) => {
        const target = ev.target;
        if (ev.newState === "open" && target && target.getAttribute("popover") === "hint") {
          target.popover = "auto";
        }
      }, true);
    }
  } catch {}
})();

function applyColorScheme(mode) {
  COLOR_SCHEME = (mode === "light" || mode === "dark") ? mode : "system";
  const meta = document.querySelector('meta[name="color-scheme"]');
  const btn = document.getElementById("btnColorScheme");
  if (COLOR_SCHEME === "system") {
    try { localStorage.removeItem("microduck_color_scheme"); } catch {}
    if (meta) meta.content = "light dark";
    if (btn) btn.textContent = "☀/☾ System";
  } else {
    try { localStorage.setItem("microduck_color_scheme", COLOR_SCHEME); } catch {}
    if (meta) meta.content = COLOR_SCHEME;
    if (btn) btn.textContent = COLOR_SCHEME === "dark" ? "☾ Dunkel" : "☀ Hell";
  }
}
function cycleColorScheme() {
  const order = ["system", "dark", "light"];
  applyColorScheme(order[(order.indexOf(COLOR_SCHEME) + 1) % order.length]);
}
window.addEventListener("storage", e => {
  if (e.key === "microduck_color_scheme") applyColorScheme(e.newValue || "system");
});

function escHtml(s) {
  return String(s == null ? "" : s).replace(/[&<>"']/g, c => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" }[c]));
}

function safeMediaUrl(u) {
  if (!u || typeof u !== "string") return "";
  const trimmed = u.trim();
  if (/^https?:\/\//i.test(trimmed)) return trimmed;
  return "";
}

// ── i18n Engine (5 Languages: de, en, fr, es, zh) ──
function t(key, fallback, vars) {
  let str = (I18N_STRINGS && typeof I18N_STRINGS[key] === "string") ? I18N_STRINGS[key] : (fallback != null ? fallback : key);
  if (vars && typeof vars === "object") {
    for (const [k, v] of Object.entries(vars)) {
      str = str.replace(new RegExp("\\{" + k + "\\}", "g"), String(v == null ? "" : v));
    }
  }
  return str;
}

function detectInitialLanguage(serverLang) {
  if (serverLang && SUPPORTED_LANGS.includes(String(serverLang).toLowerCase())) {
    return String(serverLang).toLowerCase();
  }
  try {
    const ls = (localStorage.getItem("microduck_lang") || "").toLowerCase();
    if (SUPPORTED_LANGS.includes(ls)) return ls;
  } catch {}
  const nav = (navigator.language || "").toLowerCase();
  for (const code of SUPPORTED_LANGS) {
    if (nav === code || nav.startsWith(code + "-")) return code;
  }
  return nav.startsWith("de") ? "de" : "en";
}

async function loadI18n(lang) {
  const code = SUPPORTED_LANGS.includes(lang) ? lang : "de";
  const r = await apiV3Get("/api/i18n/" + encodeURIComponent(code));
  if (r && r.ok) {
    APP_LANG = r.lang || code;
    I18N_STRINGS = r.strings || {};
    HELP_KB = r.help || { chapters: [], troubleshooting: [] };
    I18N_LOADED_LANG = APP_LANG;
    try { localStorage.setItem("microduck_lang", APP_LANG); } catch {}
    applyI18n();
  }
  return r;
}

async function setAppLanguage(lang, opts) {
  const code = SUPPORTED_LANGS.includes(lang) ? lang : "de";
  const silent = !!(opts && opts.silent);
  const res = await apiV3Post("/api/language", { lang: code });
  if (!res || !res.ok) {
    handleActionError(res, "Language switch failed");
    return;
  }
  await loadI18n(code);
  const onbDlg = document.getElementById("onboardingDialog");
  if (onbDlg && onbDlg.open) renderTutorial();
  const helpDlg = document.getElementById("helpCenterDialog");
  if (helpDlg && helpDlg.open) renderHelpCenter();
  if (document.getElementById("tab-einstellungen")?.classList.contains("visible")) renderSettingsSection();
  refreshV4Companion();
  if (!silent) {
    const meta = LANG_META[code] || { native: code.toUpperCase() };
    showToast(t("settings.language_changed", "Sprache auf {language} umgestellt.", { language: meta.native }), { type: "ok", durationMs: 3200 });
  }
}

function applyI18n() {
  document.documentElement.lang = APP_LANG;
  document.querySelectorAll("[data-i18n]").forEach(el => {
    const key = el.getAttribute("data-i18n");
    if (key && I18N_STRINGS[key]) el.textContent = I18N_STRINGS[key];
  });
  document.querySelectorAll("[data-i18n-placeholder]").forEach(el => {
    const key = el.getAttribute("data-i18n-placeholder");
    if (key && I18N_STRINGS[key]) el.setAttribute("placeholder", I18N_STRINGS[key]);
  });
  document.querySelectorAll("[data-i18n-title]").forEach(el => {
    const key = el.getAttribute("data-i18n-title");
    if (key && I18N_STRINGS[key]) el.setAttribute("title", I18N_STRINGS[key]);
  });
  document.querySelectorAll("[data-lang]").forEach(el => {
    el.classList.toggle("active-lang", el.getAttribute("data-lang") === APP_LANG);
  });
  const offTxt = document.getElementById("serverOfflineText");
  if (offTxt) offTxt.textContent = "⚠ " + t("safety.server_unreachable", "Begleitserver nicht erreichbar.");
}

// ── Global Toast Notification + Connection Fallback Banner ──
function showToast(message, opts) {
  const o = opts || {};
  const box = document.getElementById("globalToast");
  const msgEl = document.getElementById("globalToastMsg");
  const actBtn = document.getElementById("globalToastAction");
  if (!box || !msgEl) return;
  msgEl.textContent = String(message || "");
  box.className = "toast-visible toast-" + (o.type || "info");
  TOAST_ACTION_FN = (typeof o.onAction === "function") ? o.onAction : null;
  if (actBtn) {
    if (o.actionLabel && TOAST_ACTION_FN) {
      actBtn.textContent = o.actionLabel;
      actBtn.style.display = "inline-block";
    } else {
      actBtn.style.display = "none";
    }
  }
  if (TOAST_TIMER) clearTimeout(TOAST_TIMER);
  const ms = o.durationMs != null ? o.durationMs : 5500;
  if (ms > 0) TOAST_TIMER = setTimeout(hideToast, ms);
}
function hideToast() {
  const box = document.getElementById("globalToast");
  if (box) box.classList.remove("toast-visible");
  TOAST_ACTION_FN = null;
}

function setServerOffline(offline, detail) {
  SERVER_OFFLINE = !!offline;
  const banner = document.getElementById("serverOfflineBanner");
  const txt = document.getElementById("serverOfflineText");
  if (banner) banner.classList.toggle("visible-flex", SERVER_OFFLINE);
  if (SERVER_OFFLINE) {
    const msg = t("safety.server_unreachable", "Begleitserver nicht erreichbar.") + (detail ? " (" + detail + ")" : "");
    if (txt) txt.textContent = "⚠ " + msg;
    const now = Date.now();
    if (now - LAST_OFFLINE_TOAST_MS > 6000) {
      LAST_OFFLINE_TOAST_MS = now;
      showToast(msg, { type: "err", actionLabel: "↻ " + t("common.retry", "Erneut versuchen"), onAction: () => reconnectServer(), durationMs: 7000 });
    }
  }
}

async function reconnectServer() {
  showToast(t("safety.reconnecting", "Verbindung wird wiederhergestellt..."), { type: "info", durationMs: 2500 });
  await refreshAllV3();
  if (!SERVER_OFFLINE) {
    showToast(t("common.success", "Erfolgreich") + " · " + t("common.live", "Live"), { type: "ok", durationMs: 2500 });
  }
}

async function clearEmergencyStop() {
  const r = await apiV3Post("/api/v3/priority/clear-emergency", {});
  if (r && r.ok) {
    showToast("🔓 Not-Halt aufgehoben — Steuerung wieder freigegeben.", { type: "ok", durationMs: 3500 });
    await refresh();
  } else {
    handleActionError(r, "Not-Halt konnte nicht aufgehoben werden.");
  }
}

function openSettingsSection(secId) {
  const map = { connect: "v3_connect", providers: "v3_providers", safety: "v3_safety", diag: "v3_diag" };
  V3_ACTIVE_SETTINGS_SEC = map[secId] || secId || "v3_connect";
  showTab("einstellungen");
}

function handleActionError(res, fallbackMsg) {
  if (!res) return;
  if (res.network_error) return;
  if (res.ok === true) return;
  const reason = String(res.reason || res.error || "");
  const msg = String(res.message_de || res.reply || res.message || res.error || fallbackMsg || t("common.error", "Fehler"));
  if (reason === "emergency_stop_active" || /not-?stopp|not-?halt|emergency/i.test(reason + " " + msg)) {
    showToast("⛔ " + msg, {
      type: "err",
      actionLabel: "🔓 Not-Halt aufheben",
      onAction: () => clearEmergencyStop(),
      durationMs: 8000
    });
    return;
  }
  if (reason === "level_too_low" || /stufe\s*[234]|betriebsstufe|safety/i.test(reason + " " + msg)) {
    showToast("🛡 " + msg, {
      type: "warn",
      actionLabel: "⚙ " + t("settings.acc_safety", "Sicherheit"),
      onAction: () => openSettingsSection("v3_safety"),
      durationMs: 7000
    });
    return;
  }
  if (/cloud/i.test(reason + " " + msg) && /(deaktiviert|disabled|opt-?in|erlauben|blocked)/i.test(reason + " " + msg)) {
    showToast("☁ " + msg, {
      type: "warn",
      actionLabel: "🧠 " + t("settings.acc_ai", "KI & Cloud"),
      onAction: () => openSettingsSection("v3_providers"),
      durationMs: 7000
    });
    return;
  }
  showToast("⚠ " + msg, { type: "err", durationMs: 6000 });
}

// ── Safe Fetch Wrappers ──
async function _safeFetchJson(url, opts) {
  try {
    const r = await fetch(url, opts);
    setServerOffline(false);
    const text = await r.text();
    let data = null;
    try { data = text ? JSON.parse(text) : {}; }
    catch { data = { ok: false, error: "invalid_json_response", raw: text.slice(0, 200) }; }
    if (!r.ok) {
      if (data && typeof data === "object") {
        data.ok = false;
        data.http_status = r.status;
        if (!data.error && !data.message_de) data.error = "HTTP " + r.status;
      } else {
        data = { ok: false, http_status: r.status, error: "HTTP " + r.status };
      }
    }
    return data;
  } catch (err) {
    const detail = (err && err.message) ? err.message : "network_error";
    setServerOffline(true, detail);
    return {
      ok: false,
      network_error: true,
      error: "server_unreachable",
      message_de: t("safety.server_unreachable", "Begleitserver nicht erreichbar.")
    };
  }
}

async function api(body) {
  return _safeFetchJson("/api", {
    method: "POST",
    headers: { "Content-Type": "application/json", "X-Microduck-Token": TOKEN },
    body: JSON.stringify(body || {})
  });
}
async function apiV3Get(path) {
  return _safeFetchJson(path, { method: "GET" });
}
async function apiV3Post(path, body) {
  return _safeFetchJson(path, {
    method: "POST",
    headers: { "Content-Type": "application/json", "X-Microduck-Token": TOKEN },
    body: JSON.stringify(body || {})
  });
}

// ── Unified Offline Help & Troubleshooting Center ──
const HELP_ICONS = {
  wifi: "📡", shield: "🛡", mic: "🎙", brain: "🧠", eye: "👁", sparkles: "🧩",
  gamepad: "🎮", sync: "🔄", wifi_off: "📵", qr_code: "📷", volume_off: "🔇",
  lock: "🔒", chat_error: "💬", videocam_off: "📹"
};
function _pickLoc(obj, fallback) {
  if (!obj || typeof obj !== "object") return fallback || "";
  return obj[APP_LANG] || obj.en || obj.de || fallback || "";
}
function openHelpCenter(tab) {
  if (tab === "guides" || tab === "troubleshoot") HELP_ACTIVE_TAB = tab;
  const dlg = document.getElementById("helpCenterDialog");
  if (!dlg) return;
  renderHelpCenter();
  if (!dlg.open) dlg.showModal();
}
function closeHelpCenter() {
  const dlg = document.getElementById("helpCenterDialog");
  if (dlg && dlg.open) dlg.close();
}
function setHelpTab(tab) {
  HELP_ACTIVE_TAB = (tab === "troubleshoot") ? "troubleshoot" : "guides";
  renderHelpCenter();
}
function renderHelpCenter() {
  const container = document.getElementById("helpCenterContent");
  if (!container) return;
  const q = ((document.getElementById("helpSearchInput") || {}).value || "").toLowerCase().trim();
  const chapters = (HELP_KB && Array.isArray(HELP_KB.chapters)) ? HELP_KB.chapters : [];
  const troubles = (HELP_KB && Array.isArray(HELP_KB.troubleshooting)) ? HELP_KB.troubleshooting : [];

  const matchedCh = chapters.filter(ch => {
    if (!q) return true;
    const hay = [_pickLoc(ch.title), _pickLoc(ch.summary), ...(_pickLoc(ch.steps, []) || [])].join(" ").toLowerCase();
    return hay.includes(q);
  });
  const matchedTr = troubles.filter(tr => {
    if (!q) return true;
    const hay = [_pickLoc(tr.symptom), _pickLoc(tr.causes), ...(_pickLoc(tr.fixes, []) || [])].join(" ").toLowerCase();
    return hay.includes(q);
  });

  const gCnt = document.getElementById("helpGuidesCount");
  const tCnt = document.getElementById("helpTroubleshootCount");
  if (gCnt) gCnt.textContent = String(matchedCh.length);
  if (tCnt) tCnt.textContent = String(matchedTr.length);
  const tabG = document.getElementById("helpTabGuides");
  const tabT = document.getElementById("helpTabTroubleshoot");
  if (tabG) tabG.classList.toggle("tab-active", HELP_ACTIVE_TAB === "guides");
  if (tabT) tabT.classList.toggle("tab-active", HELP_ACTIVE_TAB === "troubleshoot");

  if (HELP_ACTIVE_TAB === "guides") {
    if (!matchedCh.length) {
      container.innerHTML = `<div class="hint-box">${escHtml(t("help.no_results", "Keine passenden Anleitungen oder Lösungen gefunden."))}</div>`;
      return;
    }
    container.innerHTML = matchedCh.map((ch, idx) => {
      const icon = HELP_ICONS[ch.icon] || "📖";
      const title = _pickLoc(ch.title, ch.id);
      const summary = _pickLoc(ch.summary, "");
      const steps = _pickLoc(ch.steps, []) || [];
      return `<details class="guide-item" ${(idx === 0 || !!q) ? "open" : ""}>
        <summary>${icon} ${escHtml(title)}</summary>
        <div style="font-size:12.5px;color:var(--muted);margin-top:6px">${escHtml(summary)}</div>
        <ol>${steps.map(st => `<li>${escHtml(st)}</li>`).join("")}</ol>
        ${ch.action_target ? `<div class="row" style="margin-top:8px"><button type="button" class="sticker-2 sm" data-action="help-jump" data-arg="${escHtml(ch.action_target)}">→ ${escHtml(t("common.open_settings", "Bereich öffnen"))}</button></div>` : ""}
      </details>`;
    }).join("");
  } else {
    if (!matchedTr.length) {
      container.innerHTML = `<div class="hint-box">${escHtml(t("help.no_results", "Keine passenden Anleitungen oder Lösungen gefunden."))}</div>`;
      return;
    }
    const causesLbl = t("help.causes_label", "Mögliche Ursachen");
    const fixesLbl = t("help.fixes_label", "Schritt-für-Schritt-Lösung");
    container.innerHTML = matchedTr.map(tr => {
      const icon = HELP_ICONS[tr.icon] || "🛠";
      const sym = _pickLoc(tr.symptom, tr.id);
      const causes = _pickLoc(tr.causes, "");
      const fixes = _pickLoc(tr.fixes, []) || [];
      return `<div class="help-card">
        <div style="display:flex;justify-content:space-between;align-items:center;gap:8px;flex-wrap:wrap">
          <strong>${icon} ${escHtml(sym)}</strong>
          ${tr.quick_action ? `<button type="button" class="primary sm" data-action="help-fix" data-arg="${escHtml(tr.quick_action)}">⚡ ${escHtml(t("common.retry", "Lösung starten"))}</button>` : ""}
        </div>
        <div class="help-causes"><b>${escHtml(causesLbl)}:</b> ${escHtml(causes)}</div>
        <div><b style="font-size:12.5px">${escHtml(fixesLbl)}:</b>
          <ol class="help-fixes">${fixes.map(fx => `<li>${escHtml(fx)}</li>`).join("")}</ol>
        </div>
      </div>`;
    }).join("");
  }
}

function runHelpJump(target) {
  closeHelpCenter();
  switch (target) {
    case "pairing": openSettingsSection("v3_connect"); break;
    case "safety": openSettingsSection("v3_safety"); break;
    case "audio": openSettingsSection("v3_diag"); break;
    case "ai": openSettingsSection("v3_providers"); break;
    case "attention": showTab("steuern"); break;
    case "skills": showTab("skills"); break;
    case "controller": showTab("controller"); break;
    case "backup": openSettingsSection("v3_diag"); break;
    default: showTab("einstellungen"); break;
  }
}

function runHelpFix(action) {
  closeHelpCenter();
  switch (action) {
    case "scan_lan":
      openSettingsSection("v3_connect");
      runDiscoverDucks();
      break;
    case "open_qr":
      openSettingsSection("v3_connect");
      setTimeout(() => document.getElementById("setupCodeInput")?.focus(), 120);
      break;
    case "open_audio_wizard":
      openSettingsSection("v3_diag");
      runSshPoll22();
      break;
    case "enable_walk":
      openSettingsSection("v3_safety");
      setTimeout(() => document.getElementById("levelSel")?.focus(), 120);
      break;
    case "open_ai":
      openSettingsSection("v3_providers");
      break;
    case "reconnect_camera":
      showTab("steuern");
      refreshCapabilities();
      showToast(t("safety.reconnecting", "Verbindung wird wiederhergestellt..."), { type: "info", durationMs: 3000 });
      break;
    case "open_controller":
      showTab("controller");
      break;
    default:
      openSettingsSection("v3_connect");
      break;
  }
}

// ── Unified Delegated Event Handlers (Zero Inline JS / Zero DOM XSS) ──
document.addEventListener("click", (ev) => {
  const el = ev.target && ev.target.closest ? ev.target.closest("[data-action]") : null;
  if (!el) return;
  const action = el.getAttribute("data-action");
  const arg = el.getAttribute("data-arg") || "";

  switch (action) {
    case "set-lang":
      setAppLanguage(el.getAttribute("data-lang") || "de");
      break;
    case "cycle-color-scheme":
      cycleColorScheme();
      break;
    case "toggle-theme":
      toggleTheme();
      break;
    case "show-tab":
      showTab(arg);
      break;
    case "open-settings":
      openSettingsSection(arg || "v3_connect");
      break;
    case "open-help":
      openHelpCenter();
      break;
    case "close-help":
      closeHelpCenter();
      break;
    case "close-dialog": {
      const dlg = document.getElementById(arg);
      if (dlg && dlg.open) dlg.close();
      break;
    }
    case "start-tutorial":
      closeHelpCenter();
      reopenTutorial();
      break;
    case "finish-tutorial":
      finishTutorial();
      break;
    case "step-tutorial":
      stepTutorial(Number(arg));
      break;
    case "tutorial-shortcut":
      runTutorialShortcut();
      break;
    case "help-diag":
      closeHelpCenter();
      openSettingsSection("v3_connect");
      runProbePorts(false);
      break;
    case "help-tab":
      setHelpTab(arg);
      break;
    case "help-jump":
      runHelpJump(arg);
      break;
    case "help-fix":
      runHelpFix(arg);
      break;
    case "reconnect-server":
      reconnectServer();
      break;
    case "clear-emergency":
      clearEmergencyStop();
      break;
    case "send-stop":
      sendStop();
      break;
    case "utterance":
      sendUtterance(arg);
      break;
    case "send-utt-input":
      sendInput();
      break;
    case "toggle-mood-panel":
      toggleMoodPanel();
      break;
    case "start-live":
      startLive(true);
      break;
    case "stop-live":
      stopLive();
      break;
    case "refresh-caps":
      refreshCapabilities();
      break;
    case "toggle-sensor":
      toggleSensor(arg);
      break;
    case "sim-follow":
      simulateFollowSample();
      break;
    case "steer-cmd": {
      const inp = document.getElementById("steerCmd");
      if (inp && inp.value.trim()) { sendUtterance(inp.value); inp.value = ""; }
      break;
    }
    case "set-attention":
      setAttentionMode(arg);
      break;
    case "set-joy-mode":
      setJoyMode(arg === "drive");
      break;
    case "run-builtin-skill":
      runSkill(arg);
      break;
    case "teleop-center":
      teleop("head", { pitch: 0, yaw: 0 });
      break;
    case "exec-aim-grasp":
      executeAimGrasp();
      break;
    case "skill-subtab":
      setSkillSubtab(arg);
      break;
    case "fetch-catalog-online":
      loadSkillCatalog(true);
      break;
    case "local-onnx":
      runLocalOnnxAction(arg === "install");
      break;
    case "load-professor":
      loadProfessorTemplate();
      break;
    case "add-seq-step":
      addSeqStep();
      break;
    case "save-sequence":
      saveSequence();
      break;
    case "cancel-sequence":
      cancelSequence();
      break;
    case "pad-view":
      setPadView(arg);
      break;
    case "toggle-pad-layout":
      togglePadLayout();
      break;
    case "reset-pad-bindings":
      resetPadBindings();
      break;
    case "save-pad-profile":
      saveCustomPadProfile();
      break;
    case "discover-ducks":
      runDiscoverDucks();
      break;
    case "connect-duck":
      connectDuck();
      break;
    case "toggle-qr-cam":
      toggleQrWebcam();
      break;
    case "snap-qr-cam":
      snapQrWebcam();
      break;
    case "save-pairing":
      savePairing(true);
      break;
    case "probe-ports":
      runProbePorts(arg === "1");
      break;
    case "ssh-poll22":
      runSshPoll22();
      break;
    case "ssh-fingerprint":
      runSshFingerprint();
      break;
    case "ssh-auto-install":
      runSshAutoInstall(false);
      break;
    case "ssh-accept-fp":
      runSshAutoInstall(true);
      break;
    case "ssh-install":
      runSshInstall();
      break;
    case "ssh-uninstall":
      runSshUninstall();
      break;
    case "test-duck-speaker":
      runTestDuckSpeaker();
      break;
    case "save-provider-cfg":
      saveProviderCfg();
      break;
    case "save-hub-key":
      saveHubKey();
      break;
    case "fetch-provider-models":
      runFetchProviderModels();
      break;
    case "save-routing":
      saveRoutingV2();
      break;
    case "apply-level":
      applyLevel();
      break;
    case "handover":
      handover(arg);
      break;
    case "sync-export":
      doExport();
      break;
    case "sync-import":
      doImport(arg === "preview");
      break;
    case "game-whats-missing-start":
      api({ op: "game", game: "whats_missing", step: "start", objects: ["Tasse", "Schlüssel", "Stift"] }).then(showGame);
      break;
    case "game-whats-missing-eval":
      api({ op: "game", game: "whats_missing", step: "eval", objects: ["Tasse", "Stift"] }).then(showGame);
      break;
    case "game-find-mug":
      api({ op: "game", game: "find_mug", step: "start", target: "Lieblingstasse", candidates: [{ label: "Lieblingstasse", score: 0.91, position: "links" }] }).then(showGame);
      break;
    case "game-copy-me":
      api({ op: "game", game: "copy_me", step: "start" }).then(showGame);
      break;
    case "duflex-probe":
      api({ op: "duflex_probe", novelty: 0.85, person_present: true, known_name: null }).then(r => {
        const gb = document.getElementById("gameBox");
        if (gb) gb.textContent = r.utterance || ("DuFlex: " + r.mode);
        refresh();
      });
      break;
    case "train-person-photos":
      trainPersonPhotos();
      break;
    case "test-person-photo":
      testPersonPhoto();
      break;
    case "propose-routine":
      proposeRoutine();
      break;
    case "learn-object":
      learnObject();
      break;
    case "add-memory":
      addMemory();
      break;
    case "install-detail-skill":
      installCurrentDetailSkill();
      break;
    case "remove-detail-skill":
      removeCurrentDetailSkill();
      break;
    case "save-new-duck":
      saveNewDuck();
      break;
    case "toast-close":
      hideToast();
      break;
    case "toast-action": {
      const fn = TOAST_ACTION_FN;
      hideToast();
      if (typeof fn === "function") fn();
      break;
    }
    case "exec-skill":
      executeV3Skill(arg);
      break;
    case "toggle-fav":
      toggleFavoriteSkill(arg, el.getAttribute("data-fav") === "1");
      break;
    case "open-skill-detail": {
      const repoKey = el.getAttribute("data-repo") || "";
      const item = CATALOG_BY_REPO.get(repoKey);
      if (item) openSkillDetail(item);
      break;
    }
    case "remove-seq-step":
      removeSeqStep(Number(el.getAttribute("data-idx")));
      break;
    case "run-sequence":
      runSequence(arg);
      break;
    case "delete-sequence":
      deleteSequence(arg, el.getAttribute("data-name") || "");
      break;
    case "inspect-ctrl": {
      inspectCtrl(arg);
      const dpad = el.getAttribute("data-dpad");
      if (dpad) selectDpadMode(dpad);
      break;
    }
    case "select-dpad-mode":
      selectDpadMode(arg);
      break;
    case "apply-pad-profile":
      applyPadProfile(arg);
      break;
    case "select-settings-sec":
      selectSettingsSection(arg);
      break;
    case "toggle-tip":
      toggleSettingTip(el, el.getAttribute("data-tip-id") || "");
      break;
    case "reset-v3-setting":
      resetV3Setting(arg);
      break;
    case "switch-duck":
      switchDuck(arg);
      break;
    case "delete-duck":
      deleteDuck(arg, el.getAttribute("data-name") || "");
      break;
    case "open-add-duck":
      openAddDuck(true);
      break;
    case "pick-duck":
      pickDuck(el.getAttribute("data-name") || "", el.getAttribute("data-ip") || "");
      break;
    case "delete-routine": {
      const nm = el.getAttribute("data-name") || arg;
      if (window.confirm(t("common.confirm_delete_named", "„{name}“ endgültig löschen?", { name: nm }))) {
        api({ op: "delete_routine", id: arg }).then(refresh);
      }
      break;
    }
    case "delete-object": {
      const nm = el.getAttribute("data-name") || arg;
      if (window.confirm(t("common.confirm_delete_named", "„{name}“ endgültig löschen?", { name: nm }))) {
        api({ op: "delete_object", id: arg }).then(refresh);
      }
      break;
    }
    case "delete-memory": {
      if (window.confirm(t("common.confirm_delete", "Endgültig löschen?"))) {
        api({ op: "delete_memory", id: arg }).then(refresh);
      }
      break;
    }
    case "delete-person": {
      const nm = el.getAttribute("data-name") || arg;
      if (window.confirm(t("common.confirm_delete_named", "„{name}“ endgültig löschen?", { name: nm }))) {
        api({ op: "delete_person", id: arg }).then(refresh);
      }
      break;
    }
    // ── v4.0 Actions ──
    case "proactive-tick":
      tickProactivePet();
      break;
    case "speech-play-start":
      startSpeechPlay(arg);
      break;
    case "speech-play-next":
      nextSpeechPlay();
      break;
    case "add-episode":
      addEpisode();
      break;
    case "delete-episode":
      deleteEpisode(arg);
      break;
    case "recognize-bambu":
      recognizeVisualColor(arg);
      break;
    // ── v4.1 Local Model Downloader ──
    case "refresh-local-models":
      refreshLocalModels();
      break;
    case "download-local-model":
      downloadLocalModel(arg);
      break;
    case "cancel-local-model":
      cancelLocalModel(arg);
      break;
    case "delete-local-model":
      deleteLocalModel(arg, el.getAttribute("data-name") || arg);
      break;
    default:
      break;
  }
});

document.addEventListener("change", (ev) => {
  const el = ev.target && ev.target.closest ? ev.target.closest("[data-change-action]") : null;
  if (!el) return;
  const act = el.getAttribute("data-change-action");
  switch (act) {
    case "switch-duck":
      switchDuck(el.value);
      break;
    case "update-gaze-params":
      updateGazeParams();
      break;
    case "filter-catalog":
      loadSkillCatalog(false);
      break;
    case "render-seq-draft":
      renderSeqDraft();
      break;
    case "toggle-expert-mode":
      document.body.classList.toggle("show-expert", !!el.checked);
      break;
    case "decode-qr-photo":
      decodeQrPhotoFile(el);
      break;
    case "toggle-bool":
      toggleBool(el.getAttribute("data-field") || "", !!el.checked);
      break;
    case "hub-provider-change":
      onHubProviderChange();
      break;
    case "populate-route":
      populateRouteModelSelect(el.getAttribute("data-role") || "chat");
      break;
    case "bind-pad-key":
      bindPadKey(el.getAttribute("data-key") || "", el.value);
      break;
    case "save-v3-setting": {
      const key = el.getAttribute("data-key") || "";
      const needsConfirm = el.getAttribute("data-confirm") === "1";
      const typ = el.getAttribute("data-type") || "text";
      const val = typ === "boolean" ? !!el.checked : (typ === "number" ? Number(el.value) : el.value);
      saveV3Setting(key, val, needsConfirm);
      break;
    }
    case "toggle-proactive":
      toggleProactivePet(!!el.checked);
      break;
    case "toggle-auto-reconnect":
      toggleAutoReconnect(!!el.checked);
      break;
    case "recognize-vis-photo":
      recognizeVisualPhoto(el);
      break;
    default:
      break;
  }
});

document.addEventListener("input", (ev) => {
  const el = ev.target;
  if (!el) return;
  if (el.id === "helpSearchInput") {
    renderHelpCenter();
    return;
  }
  const act = el.getAttribute ? el.getAttribute("data-input-action") : null;
  if (act === "filter-catalog") {
    loadSkillCatalog(false);
  } else if (act === "filter-guides") {
    renderOfflineGuides();
  } else if (act === "sync-range-num" && el.nextElementSibling) {
    el.nextElementSibling.value = el.value;
  }
});

document.addEventListener("keydown", (ev) => {
  if (ev.key !== "Enter") return;
  const el = ev.target;
  const act = el && el.getAttribute ? el.getAttribute("data-keydown-action") : null;
  if (act === "send-utt-input") {
    sendInput();
  } else if (act === "steer-cmd") {
    if (el.value.trim()) { sendUtterance(el.value); el.value = ""; }
  }
});

document.addEventListener("focusin", (ev) => {
  const el = ev.target && ev.target.closest ? ev.target.closest("[data-tip-id],[data-action='inspect-ctrl']") : null;
  if (!el) return;
  if (el.hasAttribute("data-tip-id")) showSettingTip(el, el.getAttribute("data-tip-id"));
  else if (el.getAttribute("data-action") === "inspect-ctrl") inspectCtrl(el.getAttribute("data-arg") || "");
});
document.addEventListener("focusout", (ev) => {
  const el = ev.target && ev.target.closest ? ev.target.closest("[data-tip-id]") : null;
  if (el) hideSettingTip(el.getAttribute("data-tip-id"));
});
document.addEventListener("mouseover", (ev) => {
  const el = ev.target && ev.target.closest ? ev.target.closest("[data-tip-id],[data-action='inspect-ctrl']") : null;
  if (!el) return;
  if (el.hasAttribute("data-tip-id")) showSettingTip(el, el.getAttribute("data-tip-id"));
  else if (el.getAttribute("data-action") === "inspect-ctrl") inspectCtrl(el.getAttribute("data-arg") || "");
});
document.addEventListener("mouseout", (ev) => {
  const el = ev.target && ev.target.closest ? ev.target.closest("[data-tip-id]") : null;
  if (el) hideSettingTip(el.getAttribute("data-tip-id"));
});

// ── v4.0 Living Companion Functions ──
async function refreshV4Companion() {
  const r = await apiV3Get("/api/v4/companion");
  if (!r || !r.ok) return;
  renderV4Companion(r);
}

function renderV4Companion(v4) {
  if (!v4) return;
  const rec = v4.reconnect || {};
  const pro = v4.proactive || {};
  const sp = v4.speech_play || {};

  const pillRec = document.getElementById("pillReconnect");
  if (pillRec) {
    pillRec.textContent = "Reconnect: " + (rec.phase || "idle");
    pillRec.className = "pill " + (rec.phase === "connected" ? "ok" : (rec.phase === "reconnecting" ? "warn" : "c1"));
  }
  const recDetail = document.getElementById("reconnectDetailPill");
  if (recDetail) {
    recDetail.textContent = `Phase: ${rec.phase || "idle"}${rec.next_delay_s ? " (" + rec.next_delay_s + " s)" : ""}`;
    recDetail.className = "pill " + (rec.phase === "connected" ? "ok" : "warn");
  }
  const chkRec = document.getElementById("chkAutoReconnect");
  if (chkRec) chkRec.checked = !!rec.auto_reconnect;

  const chkPro = document.getElementById("chkProactivePet");
  if (chkPro) chkPro.checked = !!pro.enabled;
  const proBox = document.getElementById("proactiveStatusBox");
  if (proBox) {
    const ld = pro.last_decision || {};
    proBox.textContent = `Status: ${pro.enabled ? "Aktiv" : "Pausiert"} · Ruhezeit ${pro.quiet_hours || "22:00-07:00"} · Letzte Aktion: ${ld.mode || "stay_silent"} (${ld.reason || "bereit"})`;
  }

  const epList = document.getElementById("episodesList");
  if (epList) {
    const eps = v4.episodes || [];
    epList.innerHTML = eps.length
      ? eps.map(ep =>
          `<li><span><b>${escHtml(ep.summary)}</b>` +
          `${ep.person_name ? " · 👤 " + escHtml(ep.person_name) : ""}` +
          `${ep.object_label ? " · 🎯 " + escHtml(ep.object_label) : ""}` +
          `${ep.mood ? " · " + escHtml(ep.mood) : ""}</span>` +
          `<button type="button" class="sm" data-action="delete-episode" data-arg="${escHtml(ep.id)}">✕</button></li>`
        ).join("")
      : '<li style="color:var(--muted)">Noch keine gemeinsamen Episoden gespeichert.</li>';
  }

  const visList = document.getElementById("visObjList");
  if (visList) {
    const objs = v4.visual_objects || [];
    visList.innerHTML = objs.length
      ? objs.map(o => `<li><span>👁 <b>${escHtml(o.label)}</b> <small>(${o.dim || 96}-D Offline-Profil)</small></span></li>`).join("")
      : '<li style="color:var(--muted)">Noch keine eigenen 96-D Objektprofile gespeichert (4 Bambu-3D-Spielsteine sind direkt erkennbar).</li>';
  }

  const spDisc = document.getElementById("speechPlayDisclaimer");
  if (spDisc && sp.disclaimer) spDisc.textContent = sp.disclaimer;
  const spBox = document.getElementById("speechPlayPromptBox");
  if (spBox && sp.active && sp.current_prompt) {
    spBox.textContent = `[${sp.title || sp.activity}] ${sp.current_prompt}`;
  }
}

async function toggleProactivePet(enabled) {
  const r = await apiV3Post("/api/v4/proactive/toggle", { enabled });
  if (r.ok) {
    showToast(enabled ? "✨ Proaktive DuFlex-Begleitung aktiviert." : "😴 Proaktive Begleitung pausiert.", { type: "ok", durationMs: 2500 });
    refreshV4Companion();
  } else {
    handleActionError(r);
  }
}

async function tickProactivePet() {
  const r = await apiV3Post("/api/v4/proactive/tick", { scene_novelty: 0.72, person_present: true });
  if (r.ok && r.decision) {
    const d = r.decision;
    const msg = d.utterance || `DuFlex-Impuls: ${d.mode} (${d.gesture || d.reason})`;
    const box = document.getElementById("proactiveStatusBox");
    if (box) box.textContent = msg;
    showToast("✨ " + msg, { type: "info", durationMs: 3200 });
    refreshV4Companion();
  } else {
    handleActionError(r);
  }
}

async function toggleAutoReconnect(enabled) {
  const r = await apiV3Post("/api/v4/reconnect/config", { auto_reconnect: enabled });
  if (r.ok) {
    showToast(enabled ? "🔄 Auto-Reconnect aktiv (Backoff 1–30 s)." : "Auto-Reconnect deaktiviert.", { type: "ok", durationMs: 2500 });
    refreshV4Companion();
  } else {
    handleActionError(r);
  }
}

async function addEpisode() {
  const summary = (document.getElementById("epSummary")?.value || "").trim();
  const person_name = (document.getElementById("epPerson")?.value || "").trim();
  const object_label = (document.getElementById("epObject")?.value || "").trim();
  const mood = (document.getElementById("epMood")?.value || "").trim();
  if (!summary) {
    showToast("Bitte gib eine kurze Zusammenfassung für das Erlebnis ein.", { type: "warn" });
    return;
  }
  const r = await apiV3Post("/api/v4/episodes/add", { summary, person_name, object_label, mood });
  if (r.ok) {
    document.getElementById("epSummary").value = "";
    document.getElementById("epPerson").value = "";
    document.getElementById("epObject").value = "";
    document.getElementById("epMood").value = "";
    showToast("📖 Gemeinsames Erlebnis gespeichert.", { type: "ok", durationMs: 2800 });
    refreshV4Companion();
  } else {
    handleActionError(r);
  }
}

async function deleteEpisode(id) {
  if (!window.confirm(t("common.confirm_delete", "Endgültig löschen?"))) return;
  await apiV3Post("/api/v4/episodes/delete", { id });
  refreshV4Companion();
}

async function recognizeVisualColor(preset) {
  const save_label = (document.getElementById("visObjLabel")?.value || "").trim();
  const r = await apiV3Post("/api/v4/objects/recognize-color", { color_preset: preset, save_label });
  displayVisualRecognition(r);
}

async function recognizeVisualPhoto(inp) {
  const f = (inp.files || [])[0];
  if (!f) return;
  const p = await fileToRamPayloads(f);
  inp.value = "";
  const save_label = (document.getElementById("visObjLabel")?.value || "").trim();
  const r = await apiV3Post("/api/v4/objects/recognize-color", { image_b64: p.imageB64, save_label });
  displayVisualRecognition(r);
}

function displayVisualRecognition(r) {
  const box = document.getElementById("visObjResult");
  if (!r || !r.ok) {
    handleActionError(r, "Visuelle Erkennung fehlgeschlagen.");
    return;
  }
  const parts = [];
  if (r.saved_profile) {
    parts.push(`Gespeichert: ${r.saved_profile.label} (${r.descriptor_dim}-D)`);
    const lblEl = document.getElementById("visObjLabel");
    if (lblEl) lblEl.value = "";
  }
  if (r.bambu_toy && r.bambu_toy.detected) {
    parts.push(`3D-Spielstein erkannt: ${r.bambu_toy.label_de} (${Math.round(r.bambu_toy.confidence * 100)} %)`);
  }
  if (r.object_match && r.object_match.matched) {
    parts.push(`Eigenes Objekt: ${r.object_match.label} (Score ${r.object_match.score})`);
  }
  if (!parts.length) {
    parts.push(`96-D Offline-Signatur berechnet · kein bekanntes Objekt / kein 3D-Spielstein über Schwellwert.`);
  }
  if (box) box.textContent = parts.join(" · ");
  refreshV4Companion();
}

async function startSpeechPlay(activity) {
  const r = await apiV3Post("/api/v4/speech-play/start", { activity, lang: APP_LANG });
  if (r.ok) {
    const box = document.getElementById("speechPlayPromptBox");
    if (box) box.textContent = `[${r.title}] ${r.prompt}`;
    const disc = document.getElementById("speechPlayDisclaimer");
    if (disc && r.disclaimer) disc.textContent = r.disclaimer;
    showToast("🗣 " + r.title, { type: "ok", durationMs: 2500 });
  } else {
    handleActionError(r);
  }
}

async function nextSpeechPlay() {
  const r = await apiV3Post("/api/v4/speech-play/next", { lang: APP_LANG });
  if (r.ok) {
    const box = document.getElementById("speechPlayPromptBox");
    if (box) box.textContent = `[${r.title}] ${r.prompt}`;
  } else {
    await startSpeechPlay("vocab_explorer");
  }
}

// ── Multi-Duck Switcher ──
function openAddDuck(open) {
  const dlg = document.getElementById("addDuckDialog");
  if (!dlg) return;
  if (open) { if (!dlg.open) dlg.showModal(); }
  else { if (dlg.open) dlg.close(); }
}
async function saveNewDuck() {
  const name = document.getElementById("newDuckName").value.trim();
  const ip = document.getElementById("newDuckIp").value.trim();
  const serial = document.getElementById("newDuckSerial").value.trim();
  const is_simulated = document.getElementById("newDuckSim").checked;
  if (!name) return;
  const r = await apiV3Post("/api/v3/ducks", { name, ip, serial, is_simulated, select: true });
  if (r.ok) {
    document.getElementById("newDuckName").value = "";
    document.getElementById("newDuckIp").value = "";
    document.getElementById("newDuckSerial").value = "";
    openAddDuck(false);
    await refreshAllV3();
  }
}
async function switchDuck(duckId) {
  if (!duckId) return;
  await apiV3Post("/api/v3/ducks/switch", { duck_id: duckId });
  await refreshAllV3();
}
async function refreshCapabilities() {
  await apiV3Post("/api/v3/capabilities/refresh", {});
  await refreshAllV3();
}

// ── Navigation ──
function showTab(id) {
  if (id !== "einstellungen") stopQrWebcam();
  ["ente", "steuern", "skills", "controller", "einstellungen", "spielen", "merken"].forEach(tabId => {
    const sec = document.getElementById("tab-" + tabId);
    const nav = document.getElementById("nav-" + tabId);
    if (sec) sec.classList.toggle("visible", tabId === id);
    if (nav) nav.classList.toggle("tab-active", tabId === id);
  });
  if (id === "steuern") { drawAtari(0, 0); loadInstalledSkills(); }
  if (id === "skills") { loadInstalledSkills(); loadSkillCatalog(false); loadSequences(); }
  if (id === "controller") { loadControllerTab(); }
  if (id === "einstellungen") { loadSettingsTab(); }
  if (id === "spielen" || id === "merken") { refreshV4Companion(); }
}

// ── Attention & Tracking Overlay ──
async function setAttentionMode(mode) {
  const walkConfirmed = document.getElementById("chkFollowWalkConfirm").checked;
  const walkEnabled = (mode === "follow_me") && walkConfirmed;
  const r = await apiV3Post("/api/v3/attention/mode", { mode, walk_enabled: walkEnabled, walk_confirmed: walkConfirmed });
  document.getElementById("attentionStatusBox").textContent = r.ok
    ? `Modus: ${r.label_de} · Laufen: ${r.walk_enabled ? "FREIGEGEBEN" : "AUS"} · Biometrie-Profile: 0`
    : (r.message_de || r.error);
  if (!r.ok) handleActionError(r);
  await refresh();
}
async function updateGazeParams() {
  const dz = Number(document.getElementById("rngDeadzone").value);
  const ema = Number(document.getElementById("rngEma").value);
  const spd = Number(document.getElementById("rngMaxSpd").value);
  document.getElementById("lblDeadzone").textContent = String(dz);
  document.getElementById("lblEma").textContent = ema.toFixed(2);
  document.getElementById("lblMaxSpd").textContent = spd.toFixed(2);
  await apiV3Post("/api/v3/attention/params", { deadzone_pct: dz, ema_alpha: ema, max_angular_speed: spd });
  const dzW = Math.round(dz * 8);
  const dzH = Math.round(dz * 4.8);
  const rEl = document.getElementById("ovDeadzone");
  rEl.setAttribute("x", String(200 - dzW / 2));
  rEl.setAttribute("y", String(120 - dzH / 2));
  rEl.setAttribute("width", String(dzW));
  rEl.setAttribute("height", String(dzH));
}
async function simulateFollowSample() {
  const nf = await apiV3Post("/api/v3/attention/native-follow", {
    follow: { camera: "720p30", target: { label: "person", cx: 0.62, cy: 0.44, w: 0.24, h: 0.46 }, target_m: 1.15, stop_m: 0.35, clipped: false, age_ms: 85, seen: true }
  });
  await apiV3Post("/api/v3/attention/step", { detections: [{ track_id: "p1", kind: "person", cx: 0.62, cy: 0.44, w: 0.24, h: 0.46, distance_m: 1.15 }], dt: 0.1 });
  renderTrackingOverlay(nf.native_follow);
  await refresh();
}
function renderTrackingOverlay(nf, att) {
  const box = document.getElementById("ovTargetBox");
  const dot = document.getElementById("ovGazeDot");
  const hud = document.getElementById("overlayHudText");
  if (!box || !dot || !hud) return;
  if (nf && nf.present && nf.seen && nf.target) {
    const w = Math.round((nf.target.w || 0.25) * 400);
    const h = Math.round((nf.target.h || 0.45) * 240);
    const x = Math.round((nf.target.cx || 0.5) * 400 - w / 2);
    const y = Math.round((nf.target.cy || 0.5) * 240 - h / 2);
    box.setAttribute("x", String(x)); box.setAttribute("y", String(y));
    box.setAttribute("width", String(w)); box.setAttribute("height", String(h));
    box.setAttribute("stroke", nf.clipped ? "#ffe14d" : "#4ade80");
    box.style.display = "block";
    hud.textContent = nf.overlay_label_de + " · Keine biometrischen Profile.";
  } else {
    box.style.display = "none";
    hud.textContent = (nf && nf.overlay_label_de) ? nf.overlay_label_de : "Keine aktiven Ziel-Boxen · Rein geometrisches Tracking.";
  }
  if (att && att.head) {
    const gx = 200 - (att.head.head_yaw || 0) * 180;
    const gy = 120 - (att.head.head_pitch || 0) * 180;
    dot.setAttribute("cx", String(Math.max(12, Math.min(388, gx))));
    dot.setAttribute("cy", String(Math.max(12, Math.min(228, gy))));
  }
}

// ── Dynamic Skills & Aim Grasp ──
async function loadInstalledSkills() {
  const r = await apiV3Get("/api/v3/skills/installed");
  V3_INSTALLED_SKILLS = r.skills || [];
  renderDynamicSkills();
  renderHomeFavorites();
}
function renderHomeFavorites() {
  const el = document.getElementById("homeFavSkills");
  if (!el) return;
  const favs = V3_INSTALLED_SKILLS.filter(s => s.favorite).slice(0, 6);
  el.innerHTML = favs.length
    ? favs.map(s => `<button type="button" class="sticker-1 sm" data-action="exec-skill" data-arg="${escHtml(s.name)}">★ ${escHtml(s.label_de || s.name)}</button>`).join("")
    : '<span style="font-size:12px;color:var(--muted)">Noch keine Favoriten gewählt.</span>';
}
function renderDynamicSkills() {
  const container = document.getElementById("dynamicSkillsContainer");
  if (!container) return;
  const byCat = {};
  for (const s of V3_INSTALLED_SKILLS) {
    const c = s.category || "Allgemein";
    (byCat[c] = byCat[c] || []).push(s);
  }
  container.innerHTML = Object.entries(byCat).map(([cat, list]) =>
    `<div style="border:2px solid var(--border);border-radius:10px;padding:8px 10px;background:var(--surface-2)">
      <div style="font-size:11.5px;font-weight:900;text-transform:uppercase;color:var(--muted)">${escHtml(cat)}</div>
      <div class="row" style="margin-top:6px">${list.map(s =>
        `<button type="button" class="sm ${s.favorite ? 'sticker-1' : ''}" data-action="exec-skill" data-arg="${escHtml(s.name)}" title="Pose: ${escHtml(s.entry_pose || 'standing')}">${s.favorite ? '★ ' : ''}${escHtml(s.label_de || s.name)}</button>`
      ).join("")}</div>
    </div>`
  ).join("");
}
async function executeV3Skill(name, extra) {
  const r = await apiV3Post("/api/v3/skills/execute", { name, ...(extra || {}) });
  const msg = r.message_de || r.error || "";
  document.getElementById("skillExecStatus").textContent = msg;
  if (msg) document.getElementById("replyBox").textContent = "„" + msg + "“";
  if (!r.ok) handleActionError(r);
  else showToast("▶ " + msg, { type: "ok", durationMs: 2800 });
  refresh();
}
async function executeAimGrasp() {
  const x = Number(document.getElementById("aimX").value);
  const y = Number(document.getElementById("aimY").value);
  const chk = await apiV3Post("/api/v3/skills/validate", {
    command: [x, y, 0.0],
    command_min: [0.05, -0.05, 0.0],
    command_max: [0.15, 0.05, 0.0]
  });
  if (!chk.ok) {
    document.getElementById("skillExecStatus").textContent = chk.message_de;
    return;
  }
  await executeV3Skill("ground_pick", { command: chk.command });
}

// ── Skill App-Store, Detail Modal, Local ONNX Import & Unified Trick Builder ──
function setSkillSubtab(sub) {
  V3_SKILL_SUBTAB = sub;
  ["discover", "official", "community", "installed", "favorites", "custom"].forEach(s => {
    const btn = document.getElementById("stab-" + s);
    if (btn) btn.classList.toggle("tab-active", s === sub);
  });
  const isCustom = (sub === "custom");
  document.getElementById("storeFilterBar").style.display = isCustom ? "none" : "flex";
  document.getElementById("skillStoreGrid").style.display = isCustom ? "none" : "grid";
  document.getElementById("skillCustomPane").style.display = isCustom ? "grid" : "none";
  if (isCustom) { renderSeqDraft(); loadSequences(); }
  else { loadSkillCatalog(false); }
}

async function loadSkillCatalog(online) {
  const q = document.getElementById("skillSearch").value || "";
  const author = document.getElementById("skillAuthorFilter").value || "";
  const category = document.getElementById("skillCatFilter").value || "";
  const sort = document.getElementById("skillSort").value || "popularity";
  const compatible = document.getElementById("chkCompatibleOnly").checked ? "1" : "0";
  let source = "all";
  if (V3_SKILL_SUBTAB === "official") source = "official";
  if (V3_SKILL_SUBTAB === "community") source = "community";

  const params = new URLSearchParams({ q, author, category, source, compatible, sort, online: online ? "1" : "0" });
  const r = await apiV3Get("/api/v3/skills/catalog?" + params.toString());
  const note = document.getElementById("storeStatusNote");
  if (r.warning) { note.style.display = "block"; note.textContent = r.warning; }
  else { note.style.display = "none"; }

  const aSel = document.getElementById("skillAuthorFilter");
  if (aSel.options.length <= 1 && r.authors) {
    aSel.innerHTML = '<option value="">Alle Entwickler</option>' + r.authors.map(a => `<option value="${escHtml(a)}">${escHtml(a)}</option>`).join("");
  }
  const cSel = document.getElementById("skillCatFilter");
  if (cSel.options.length <= 1 && r.categories) {
    cSel.innerHTML = '<option value="">Alle Kategorien</option>' + r.categories.map(c => `<option value="${escHtml(c)}">${escHtml(c)}</option>`).join("");
  }

  let items = r.items || [];
  const installedSet = new Set(V3_INSTALLED_SKILLS.map(s => s.name));
  const favSet = new Set(V3_INSTALLED_SKILLS.filter(s => s.favorite).map(s => s.name));

  if (V3_SKILL_SUBTAB === "installed") {
    items = V3_INSTALLED_SKILLS.map(s => ({
      repo_id: s.repo_id || ("installed/" + s.name),
      skill_name: s.name,
      title: s.label_de || s.name,
      author: s.builtin ? "pollen-robotics" : "Installiert",
      is_official: !!s.builtin || !!s.is_official,
      category: s.category || "Skill",
      description_de: `Pose: ${s.entry_pose || 'standing'} · Typ: ${s.kind || 'episodic'}`,
      entry_pose: s.entry_pose || "standing",
      model_api: s.model_api || 1,
      obs_len: s.obs_len || 61,
      action_len: s.action_len || 14,
      compatible: true,
      hardware_badge_de: s.builtin ? "Eingebaut (Hardware)" : "Installiert",
      downloads: 0, likes: 0
    }));
  } else if (V3_SKILL_SUBTAB === "favorites") {
    items = V3_INSTALLED_SKILLS.filter(s => s.favorite).map(s => ({
      repo_id: s.repo_id || ("fav/" + s.name),
      skill_name: s.name, title: s.label_de || s.name,
      author: s.builtin ? "pollen-robotics" : "Favorit",
      is_official: !!s.builtin || !!s.is_official,
      category: s.category || "Favorit",
      description_de: `Favorisierter Skill · Pose: ${s.entry_pose || 'standing'}`,
      entry_pose: s.entry_pose || "standing", model_api: s.model_api || 1,
      obs_len: s.obs_len || 61, action_len: s.action_len || 14, compatible: true,
      hardware_badge_de: "Favorit"
    }));
  }

  const grid = document.getElementById("skillStoreGrid");
  CATALOG_BY_REPO.clear();
  if (!items.length) {
    grid.innerHTML = '<div class="hint-box">Keine Skills für diese Filter gefunden.</div>';
    return;
  }
  grid.innerHTML = items.map((it, idx) => {
    const repoKey = String(it.repo_id || ("skill:" + it.skill_name)) + "#" + idx;
    CATALOG_BY_REPO.set(repoKey, it);
    const isInst = installedSet.has(it.skill_name);
    const isFav = favSet.has(it.skill_name);
    return `<div class="skill-card">
      <div class="skill-card-head">
        <div>
          <strong>${escHtml(it.title)}</strong>
          <div style="font-size:11.5px;color:var(--muted)">${escHtml(it.author)} · ${escHtml(it.category || 'Skill')}</div>
        </div>
        <button type="button" class="sm" data-action="toggle-fav" data-arg="${escHtml(it.skill_name)}" data-fav="${!isFav ? '1' : '0'}" title="Favorit umschalten">${isFav ? '★' : '☆'}</button>
      </div>
      <div style="display:flex;gap:5px;flex-wrap:wrap">
        <span class="pill ${it.is_official ? 'ok' : 'c3'}">${it.is_official ? 'Offiziell' : 'Community'}</span>
        <span class="pill ${it.compatible ? 'c1' : 'err'}">API ${it.model_api || 1} · ${it.obs_len || 61}→${it.action_len || 14}</span>
        <span class="pill warn">${escHtml(it.entry_pose || 'standing')}</span>
        ${isInst ? '<span class="pill ok">Installiert</span>' : ''}
      </div>
      <div style="font-size:12px;color:var(--muted)">${escHtml(it.hardware_badge_de || 'Hardware-Test: Unbekannt')}</div>
      <div style="font-size:12.5px">${escHtml(it.description_de || '')}</div>
      <div class="row" style="margin-top:auto">
        <button type="button" class="primary sm" style="flex:1" data-action="open-skill-detail" data-repo="${escHtml(repoKey)}">Details &amp; Installieren</button>
        ${isInst ? `<button type="button" class="sticker-2 sm" data-action="exec-skill" data-arg="${escHtml(it.skill_name)}">▶ Start</button>` : ''}
      </div>
    </div>`;
  }).join("");
}

async function toggleFavoriteSkill(name, fav) {
  await apiV3Post("/api/v3/skills/favorite", { name, favorite: fav });
  await loadInstalledSkills();
  loadSkillCatalog(false);
}

function openSkillDetail(item) {
  V3_CURRENT_DETAIL = item;
  const installedSet = new Set(V3_INSTALLED_SKILLS.map(s => s.name));
  const isInst = installedSet.has(item.skill_name);
  document.getElementById("sdTitle").textContent = `${item.title} (${item.skill_name})`;
  document.getElementById("sdBadges").innerHTML =
    `<span class="pill ${item.is_official ? 'ok' : 'c3'}">${item.is_official ? 'Offiziell (Pollen)' : 'Community'}</span>` +
    `<span class="pill ${item.tested_on_hardware === true ? 'ok' : 'warn'}">${escHtml(item.hardware_badge_de || 'Hardware-Test: Unbekannt')}</span>` +
    `<span class="pill c1">Familie ${item.obs_len || 61}→${item.action_len || 14} (API ${item.model_api || 1})</span>` +
    `<span class="pill">Pose: ${escHtml(item.entry_pose || 'standing')}</span>`;
  document.getElementById("sdDesc").textContent = item.description_de || "Keine Beschreibung angegeben.";
  const prev = item.preview || {};
  const cleanPrevUrl = safeMediaUrl(prev.url);
  document.getElementById("sdPreviewBox").innerHTML = prev.available && cleanPrevUrl
    ? (prev.kind === "gif"
        ? `<strong>${escHtml(prev.label_de)}</strong><br><img src="${escHtml(cleanPrevUrl)}" alt="Skill-Vorschau" style="max-width:100%;max-height:220px;border-radius:8px;margin-top:6px">`
        : `<strong>${escHtml(prev.label_de)}</strong><br><video controls playsinline style="max-width:100%;max-height:220px;border-radius:8px;margin-top:6px" src="${escHtml(cleanPrevUrl)}"></video>`)
    : `<strong>Vorschau:</strong> ${escHtml(prev.label_de || 'Kein Vorschau-Video im Repository angegeben.')}`;
  const simLink = document.getElementById("btnSdPollenSim");
  if (simLink) {
    const repoId = item.repo_id || item.skill_name || "";
    simLink.href = `https://huggingface.co/spaces/pollen-robotics/microduck-simulator?policy=${encodeURIComponent(repoId)}`;
  }
  document.getElementById("sdMetaGrid").innerHTML =
    `<div class="port-tile"><strong>Repository</strong><span class="mono">${escHtml(item.repo_id || 'lokal')}</span></div>` +
    `<div class="port-tile"><strong>Lizenz &amp; Manifest</strong><span>${escHtml(item.license || 'Nicht angegeben')} · ${item.has_manifest_json === false ? 'Kein manifest.json (Fallback)' : 'manifest.json v2'}</span></div>` +
    `<div class="port-tile"><strong>Downloads / Likes</strong><span>${item.downloads ?? 'Nicht angegeben'} / ${item.likes ?? 'Nicht angegeben'}</span></div>`;

  document.getElementById("sdCommunityGate").style.display = item.is_official ? "none" : "block";
  document.getElementById("chkCommunityApprove").checked = false;
  document.getElementById("btnSdRemove").style.display = isInst ? "inline-block" : "none";
  document.getElementById("installProgressList").innerHTML = "";
  const dlg = document.getElementById("skillDetailDialog");
  if (!dlg.open) dlg.showModal();
}

async function installCurrentDetailSkill() {
  if (!V3_CURRENT_DETAIL) return;
  const approved = V3_CURRENT_DETAIL.is_official || document.getElementById("chkCommunityApprove").checked;
  const r = await apiV3Post("/api/v3/skills/install", {
    skill: V3_CURRENT_DETAIL,
    community_approved: approved
  });
  document.getElementById("installProgressList").innerHTML = (r.steps || []).map(st =>
    `<li><span><b>Schritt ${st.step}/${st.total}:</b> ${escHtml(st.title_de)} ${st.detail ? '· ' + escHtml(st.detail) : ''}</span>` +
    `<span class="pill ${st.ok ? 'ok' : 'err'}">${st.ok ? 'OK' : 'STOPP'}</span></li>`
  ).join("");
  if (r.ok) {
    await loadInstalledSkills();
    loadSkillCatalog(false);
    document.getElementById("btnSdRemove").style.display = "inline-block";
    showToast("✓ Skill installiert.", { type: "ok", durationMs: 3200 });
  } else {
    handleActionError(r, "Skill-Installation gestoppt.");
  }
}
async function removeCurrentDetailSkill() {
  if (!V3_CURRENT_DETAIL) return;
  const label = V3_CURRENT_DETAIL.title || V3_CURRENT_DETAIL.skill_name;
  if (!window.confirm(t("skills.confirm_uninstall", "Skill „{name}“ vom Roboter entfernen?", { name: label }))) return;
  const r = await apiV3Post("/api/v3/skills/remove", { name: V3_CURRENT_DETAIL.skill_name });
  document.getElementById("installProgressList").innerHTML = `<li><span>${escHtml(r.message_de || r.error || '')}</span></li>`;
  if (!r.ok) handleActionError(r);
  await loadInstalledSkills();
  loadSkillCatalog(false);
}

async function fileToBase64(file) {
  const buf = await file.arrayBuffer();
  const bytes = new Uint8Array(buf);
  let bin = "";
  for (let i = 0; i < bytes.length; i++) bin += String.fromCharCode(bytes[i]);
  return btoa(bin);
}
async function runLocalOnnxAction(doInstall) {
  const onnxFile = (document.getElementById("importOnnxFile").files || [])[0];
  if (!onnxFile) { document.getElementById("importResultBox").textContent = "Bitte zuerst eine .onnx-Datei wählen."; return; }
  const onnxB64 = await fileToBase64(onnxFile);
  const manFile = (document.getElementById("importManifestFile").files || [])[0];
  let manifestObj = null, manB64 = null;
  if (manFile) {
    manB64 = await fileToBase64(manFile);
    try { manifestObj = JSON.parse(await manFile.text()); } catch {}
  }
  const box = document.getElementById("importResultBox");
  box.textContent = "Prüfe ONNX-Graph & Smoke-Run via onnxruntime…";
  if (!doInstall) {
    const r = await apiV3Post("/api/v3/skills/validate", { onnx_b64: onnxB64, manifest: manifestObj });
    box.textContent = r.ok
      ? `✓ Gültige Policy! Familie ${r.obs_len}→${r.action_len} (API ${r.required_model_api}) · Smoke max_diff=${Number(r.smoke_max_diff).toExponential(2)} · SHA256=${(r.sha256 || '').slice(0, 16)}…`
      : `✕ Abgelehnt: ${(r.errors || [r.error]).join(" | ")}`;
  } else {
    const files = { [onnxFile.name]: onnxB64 };
    if (manFile && manB64) files["manifest.json"] = manB64;
    const name = document.getElementById("importSkillName").value.trim() || onnxFile.name.replace(/\.onnx$/i, "");
    const r = await apiV3Post("/api/v3/skills/import-local", { skill_name: name, files });
    box.textContent = r.ok ? `✓ ${r.message_de}` : `✕ Import abgelehnt: ${r.message_de || r.error}`;
    if (r.ok) await loadInstalledSkills();
  }
}

// ── Unified Trick Builder (Visual Sequence + Voice Trigger + Pad Button) ──
function loadProfessorTemplate() {
  document.getElementById("seqName").value = "Professor";
  document.getElementById("seqRepeats").value = "1";
  const vt = document.getElementById("seqVoiceTrigger");
  if (vt) vt.value = "professor";
  const pb = document.getElementById("seqPadButton");
  if (pb) pb.value = "";
  V3_SEQ_DRAFT = [
    { action: "head_tilt", duration_s: 1.2, label_de: "Kopf nachdenklich schief" },
    { action: "nod", duration_s: 1.0, label_de: "Weise nicken" },
    { action: "quack", duration_s: 0.7, label_de: "Zustimmendes Quak" }
  ];
  renderSeqDraft();
}
function addSeqStep() {
  if (V3_SEQ_DRAFT.length >= 12) { document.getElementById("seqStatusBox").textContent = "Maximal 12 Schritte erlaubt!"; return; }
  const sel = document.getElementById("seqAddAction");
  const dur = Math.max(0.2, Math.min(6.0, Number(document.getElementById("seqAddDur").value) || 1.0));
  V3_SEQ_DRAFT.push({ action: sel.value, duration_s: dur, label_de: sel.options[sel.selectedIndex].text });
  renderSeqDraft();
}
function removeSeqStep(idx) { V3_SEQ_DRAFT.splice(idx, 1); renderSeqDraft(); }
function renderSeqDraft() {
  const rep = Math.max(1, Math.min(3, Number(document.getElementById("seqRepeats").value) || 1));
  const dur = V3_SEQ_DRAFT.reduce((acc, s) => acc + Number(s.duration_s || 0), 0) * rep;
  document.getElementById("seqLimitsInfo").textContent =
    `Schritte: ${V3_SEQ_DRAFT.length} / 12 · Wiederholungen: ${rep} / 3 · Gesamtdauer: ${dur.toFixed(1)} s / 20,0 s`;
  document.getElementById("seqDraftList").innerHTML = V3_SEQ_DRAFT.map((s, i) =>
    `<li><span><b>${i + 1}.</b> ${escHtml(s.label_de)} (${s.duration_s} s)</span><button type="button" class="sm" data-action="remove-seq-step" data-idx="${i}">✕</button></li>`
  ).join("");
}
async function saveSequence() {
  const name = document.getElementById("seqName").value.trim();
  const repeats = Number(document.getElementById("seqRepeats").value) || 1;
  const voice_trigger = (document.getElementById("seqVoiceTrigger")?.value || "").trim();
  const pad_button = (document.getElementById("seqPadButton")?.value || "").trim();
  const r = await apiV3Post("/api/v3/sequences/save", { name, steps: V3_SEQ_DRAFT, repeats, voice_trigger, pad_button });
  document.getElementById("seqStatusBox").textContent = r.ok
    ? `Ablauf „${r.sequence.name}“ gespeichert (${r.sequence.total_duration_s} s${r.sequence.voice_trigger ? " · 🗣 " + r.sequence.voice_trigger : ""}${r.sequence.pad_button ? " · 🎮 " + r.sequence.pad_button.toUpperCase() : ""}).`
    : (r.error || "Fehler");
  if (!r.ok) handleActionError(r);
  loadSequences();
}
async function loadSequences() {
  const r = await apiV3Get("/api/v3/sequences");
  const all = [...(r.templates || []), ...(r.sequences || [])];
  document.getElementById("savedSequencesList").innerHTML = all.map(s =>
    `<li><span><b>${escHtml(s.name)}</b> (${(s.steps || []).length} Schr. · ${s.total_duration_s} s` +
    `${s.voice_trigger ? ` · 🗣 „${escHtml(s.voice_trigger)}“` : ""}` +
    `${s.pad_button ? ` · 🎮 ${escHtml(s.pad_button.toUpperCase())}` : ""}` +
    ` · <small>${escHtml(s.badge_de || '')}</small>)</span>` +
    `<span style="display:flex;gap:5px"><button type="button" class="sticker-2 sm" data-action="run-sequence" data-arg="${escHtml(s.id)}">▶ Start</button>` +
    `${s.builtin_template ? '' : `<button type="button" class="sm" data-action="delete-sequence" data-arg="${escHtml(s.id)}" data-name="${escHtml(s.name)}">✕</button>`}</span></li>`
  ).join("");
}
async function runSequence(id) {
  const r = await apiV3Post("/api/v3/sequences/run", { id });
  document.getElementById("seqStatusBox").textContent = r.message_de || r.error || "";
  if (!r.ok) handleActionError(r);
  refresh();
}
async function cancelSequence() {
  const r = await apiV3Post("/api/v3/sequences/cancel", {});
  document.getElementById("seqStatusBox").textContent = r.message_de || "Abgebrochen.";
}
async function deleteSequence(id, name) {
  if (!window.confirm(t("common.confirm_delete_named", "„{name}“ endgültig löschen?", { name: name || id }))) return;
  await apiV3Post("/api/v3/sequences/delete", { id });
  loadSequences();
}

// ── Controller Interactive SVG, 4 Modes, Profiles & 14 Offline Guides ──
async function loadControllerTab() {
  if (!V3_CONTROLLER_SPEC) {
    const r = await apiV3Get("/api/v3/controller/spec");
    V3_CONTROLLER_SPEC = r.spec;
  }
  await loadInstalledSkills();
  await loadPadBindingsAndProfiles();
  renderPadLabels();
  renderDpadModes();
  renderPadDetailGrid();
  renderOfflineGuides();
}
function setPadView(v) {
  ["front", "top", "detail"].forEach(x => document.getElementById("padView-" + x).classList.toggle("tab-active", x === v));
  document.getElementById("padSvgFront").style.display = v === "front" ? "block" : "none";
  document.getElementById("padSvgTop").style.display = v === "top" ? "block" : "none";
  document.getElementById("padDetailGrid").style.display = v === "detail" ? "grid" : "none";
}
function togglePadLayout() {
  V3_PAD_LAYOUT = (V3_PAD_LAYOUT === "nintendo_pro") ? "xbox" : "nintendo_pro";
  document.getElementById("btnPadLayout").textContent = V3_PAD_LAYOUT === "nintendo_pro" ? "Aufdruck: Nintendo Pro" : "Aufdruck: Xbox / Standard";
  renderPadLabels();
  renderPadDetailGrid();
  loadPadBindingsAndProfiles();
}
function renderPadLabels() {
  const isNin = (V3_PAD_LAYOUT === "nintendo_pro");
  document.getElementById("lblNorth").textContent = isNin ? "X" : "Y";
  document.getElementById("lblWest").textContent = isNin ? "Y" : "X";
  document.getElementById("lblEast").textContent = isNin ? "A" : "B";
  document.getElementById("lblSouth").textContent = isNin ? "B" : "A";
  document.getElementById("lblStart").textContent = isNin ? "+" : "☰";
  document.getElementById("lblSelect").textContent = isNin ? "−" : "⧉";
  document.getElementById("lblLt").textContent = isNin ? "ZL (Schnabel)" : "LT (Schnabel)";
  document.getElementById("lblRt").textContent = isNin ? "ZR (Quak)" : "RT (Quak)";
  document.getElementById("lblLb").textContent = isNin ? "L (Belegbar)" : "LB (Belegbar)";
  document.getElementById("lblRb").textContent = isNin ? "R (Belegbar)" : "RB (Belegbar)";
}
function inspectCtrl(ctrlId) {
  if (!V3_CONTROLLER_SPEC) return;
  const c = (V3_CONTROLLER_SPEC.controls || []).find(x => x.id === ctrlId);
  if (!c) return;
  document.querySelectorAll(".pad-btn").forEach(el => el.classList.toggle("active-ctrl", el.getAttribute("data-ctrl") === ctrlId));
  const label = V3_PAD_LAYOUT === "nintendo_pro" ? c.nintendo_label : c.xbox_label;
  const bound = c.bindable ? (V3_PAD_BINDINGS[c.logical_key] ?? c.default_skill) : null;
  document.getElementById("ctrlInspector").innerHTML =
    `<div style="display:flex;justify-content:space-between;align-items:center;gap:6px;flex-wrap:wrap">` +
    `<strong>${escHtml(label)} · ${escHtml(c.title_de)}</strong>` +
    `<span class="pill ${c.safety_protected ? 'err' : 'ok'}">${c.safety_protected ? '🔒 Sicherheitstaste' : 'Belegbar (' + escHtml(c.logical_key.toUpperCase()) + (bound !== null ? ': ' + escHtml(bound || 'leer') : '') + ')'}</span></div>` +
    `<div style="margin-top:6px"><b>Kurz drücken:</b> ${escHtml(c.short_press_de)}</div>` +
    `<div><b>Lang drücken:</b> ${escHtml(c.long_press_de)}</div>` +
    `<div><b>Erforderliche Haltung:</b> ${escHtml(c.required_pose_de)}</div>` +
    `<div style="color:var(--muted)"><b>Hinweis/Kombo:</b> ${escHtml(c.combos_de)}</div>`;
}
function renderPadDetailGrid() {
  if (!V3_CONTROLLER_SPEC) return;
  document.getElementById("padDetailGrid").innerHTML = (V3_CONTROLLER_SPEC.controls || []).map(c => {
    const lbl = V3_PAD_LAYOUT === "nintendo_pro" ? c.nintendo_label : c.xbox_label;
    return `<button type="button" class="sm" style="text-align:left" data-action="inspect-ctrl" data-arg="${escHtml(c.id)}">` +
      `<div>${c.safety_protected ? '🔒 ' : '🎛 '}<b>${escHtml(lbl)}</b></div><div style="font-size:11px;font-weight:600;color:var(--muted)">${escHtml(c.title_de)}</div></button>`;
  }).join("");
}
function renderDpadModes() {
  if (!V3_CONTROLLER_SPEC) return;
  const modes = V3_CONTROLLER_SPEC.modes || [];
  document.getElementById("dpadModeBtns").innerHTML = modes.map(m =>
    `<button type="button" class="sm ${m.id === V3_PAD_MODE ? 'primary' : ''}" data-action="select-dpad-mode" data-arg="${escHtml(m.id)}">${escHtml(m.title_de)}</button>`
  ).join("");
  selectDpadMode(V3_PAD_MODE);
}
function selectDpadMode(modeId) {
  V3_PAD_MODE = modeId;
  if (!V3_CONTROLLER_SPEC) return;
  const modes = V3_CONTROLLER_SPEC.modes || [];
  const m = modes.find(x => x.id === modeId) || modes[0];
  if (!m) return;
  document.querySelectorAll("#dpadModeBtns button").forEach((b, i) => {
    b.className = "sm " + (modes[i] && modes[i].id === m.id ? "primary" : "");
  });
  const rActive = m.head_moves || m.id === "move";
  ["vecLUp", "vecLDown", "vecLLeft", "vecLRight"].forEach(id => document.getElementById(id).setAttribute("stroke", m.body_moves ? "#4ade80" : "#38e8f8"));
  ["vecRUp", "vecRDown"].forEach(id => document.getElementById(id).setAttribute("stroke", m.id === "move" ? "#555" : "#e62e83"));
  ["vecRLeft", "vecRRight"].forEach(id => document.getElementById(id).setAttribute("stroke", rActive ? "#e62e83" : "#555"));
  document.getElementById("dpadModeDetail").innerHTML =
    `<strong>${escHtml(m.short_de)}</strong> — ${escHtml(m.description_de)}` +
    `<div class="grid2" style="margin-top:8px">` +
    `<div class="port-tile"><strong>Linker Stick</strong><small>▲ ${escHtml(m.left_stick.up_de)} · ▼ ${escHtml(m.left_stick.down_de)}<br>◀ ${escHtml(m.left_stick.left_de)} · ▶ ${escHtml(m.left_stick.right_de)}</small></div>` +
    `<div class="port-tile"><strong>Rechter Stick</strong><small>▲ ${escHtml(m.right_stick.up_de)} · ▼ ${escHtml(m.right_stick.down_de)}<br>◀ ${escHtml(m.right_stick.left_de)} · ▶ ${escHtml(m.right_stick.right_de)}</small></div>` +
    `</div>`;
}

async function loadPadBindingsAndProfiles() {
  const [br, pr] = await Promise.all([apiV3Get("/api/v3/controller/bindings"), apiV3Get("/api/v3/controller/profiles")]);
  V3_PAD_BINDINGS = br.bindings || {};
  const warn = document.getElementById("padMissingWarn");
  if ((br.missing_skills || []).length) {
    warn.style.display = "block";
    warn.textContent = "⚠ Fehlende Skills in Tastenbelegung: " + br.missing_skills.map(m => `${m.key.toUpperCase()}→${m.skill}`).join(", ");
  } else {
    warn.style.display = "none";
  }

  const keyMeta = [
    { k: "a", nin: "B (unten)", xbox: "A (unten)" },
    { k: "b", nin: "A (rechts)", xbox: "B (rechts)" },
    { k: "x", nin: "Y (links)", xbox: "X (links)" },
    { k: "y", nin: "X (oben)", xbox: "Y (oben)" },
    { k: "lb", nin: "L (Schulter links)", xbox: "LB (Schulter links)" },
    { k: "rb", nin: "R (Schulter rechts)", xbox: "RB (Schulter rechts)" }
  ];
  const skillOpts = ["", ...V3_INSTALLED_SKILLS.map(s => s.name)];
  document.getElementById("padBindingsRows").innerHTML = keyMeta.map(km => {
    const cur = V3_PAD_BINDINGS[km.k] || "";
    const opts = skillOpts.includes(cur) ? skillOpts : [...skillOpts, cur];
    const lbl = V3_PAD_LAYOUT === "nintendo_pro" ? `${km.nin} [${km.k}]` : `${km.xbox} [${km.k}]`;
    return `<div style="display:flex;justify-content:space-between;align-items:center;gap:8px;padding:7px 10px;border:2px solid var(--border);border-radius:10px;background:var(--surface-2)">
      <strong style="font-size:13px">${escHtml(lbl)}</strong>
      <select data-change-action="bind-pad-key" data-key="${escHtml(km.k)}" style="min-width:190px">${opts.map(o => `<option value="${escHtml(o)}" ${o === cur ? 'selected' : ''}>${escHtml(o || '— unbelegt —')}</option>`).join("")}</select>
    </div>`;
  }).join("");

  document.getElementById("padProfileBtns").innerHTML = (pr.profiles || []).map(p =>
    `<button type="button" class="sm ${p.name === pr.active_profile ? 'primary' : ''}" data-action="apply-pad-profile" data-arg="${escHtml(p.name)}">${escHtml(p.name)}</button>`
  ).join("");
}
async function bindPadKey(key, skill) {
  const r = await apiV3Post("/api/v3/controller/bind", { key, skill });
  document.getElementById("padConfigStatus").textContent = r.message_de || r.error || "";
  if (!r.ok) handleActionError(r);
  loadPadBindingsAndProfiles();
}
async function resetPadBindings() {
  if (!window.confirm(t("controller.reset_all", "Alle Belegungen zurücksetzen") + "?")) return;
  const r = await apiV3Post("/api/v3/controller/reset", {});
  document.getElementById("padConfigStatus").textContent = r.message_de || r.error || "";
  loadPadBindingsAndProfiles();
}
async function applyPadProfile(name) {
  const r = await apiV3Post("/api/v3/controller/profiles/apply", { name });
  document.getElementById("padConfigStatus").textContent = r.message_de || r.error || "";
  loadPadBindingsAndProfiles();
}
async function saveCustomPadProfile() {
  const name = document.getElementById("newProfileName").value.trim();
  if (!name) return;
  const r = await apiV3Post("/api/v3/controller/profiles/save", { name, bindings: V3_PAD_BINDINGS });
  document.getElementById("newProfileName").value = "";
  document.getElementById("padConfigStatus").textContent = r.ok ? `Profil „${name}“ gespeichert.` : (r.error || "Fehler");
  loadPadBindingsAndProfiles();
}
function renderOfflineGuides() {
  if (!V3_CONTROLLER_SPEC) return;
  const q = (document.getElementById("guideSearch").value || "").toLowerCase().trim();
  const guides = (V3_CONTROLLER_SPEC.guides || []).filter(g => !q || g.title_de.toLowerCase().includes(q) || g.steps_de.join(" ").toLowerCase().includes(q));
  document.getElementById("guidesContainer").innerHTML = guides.map((g, idx) =>
    `<details class="guide-item"><summary>${idx + 1}. ${escHtml(g.title_de)}</summary><ol>${g.steps_de.map(st => `<li>${escHtml(st)}</li>`).join("")}</ol></details>`
  ).join("");
}

// ── Unified Settings Tab (12 Structured Sections — Inline Werkstatt!) ──
async function loadSettingsTab() {
  V3_SETTINGS_BUNDLE = await apiV3Get("/api/v3/settings");
  const rail = document.getElementById("settingsRail");
  const allSecs = [
    ...(V3_SETTINGS_BUNDLE.sections || []).map((s, i) => ({ id: s.id, title_de: `${i + 1} · ${s.title_de}` })),
    ...EXTRA_SETTINGS_SECTIONS
  ];
  rail.innerHTML = allSecs.map(s =>
    `<button type="button" class="sm ${s.id === V3_ACTIVE_SETTINGS_SEC ? 'tab-active' : ''}" data-action="select-settings-sec" data-arg="${escHtml(s.id)}">${escHtml(s.title_de)}</button>`
  ).join("");
  renderSettingsSection();
}
function selectSettingsSection(secId) {
  if (secId !== "v3_connect") stopQrWebcam();
  V3_ACTIVE_SETTINGS_SEC = secId;
  loadSettingsTab();
}
function renderSettingsSection() {
  if (!V3_SETTINGS_BUNDLE) return;
  const conflicts = V3_SETTINGS_BUNDLE.conflicts || [];
  const cBox = document.getElementById("settingsConflictsBox");
  if (conflicts.length) {
    cBox.style.display = "block";
    cBox.innerHTML = "<strong>⚠ Konflikthinweise:</strong><br>" + conflicts.map(c => "• " + escHtml(c.message_de)).join("<br>");
  } else {
    cBox.style.display = "none";
  }
  document.getElementById("settingsDuckBadge").textContent = "Ente: " + V3_SETTINGS_BUNDLE.duck_id;

  const body = document.getElementById("settingsPanelBody");
  const isInline = INLINE_SETTINGS_IDS.includes(V3_ACTIVE_SETTINGS_SEC);

  INLINE_SETTINGS_IDS.forEach(id => {
    const pane = document.getElementById("settingsPane-" + id);
    if (pane) pane.classList.toggle("visible", id === V3_ACTIVE_SETTINGS_SEC);
  });

  if (isInline) {
    body.style.display = "none";
    const meta = EXTRA_SETTINGS_SECTIONS.find(s => s.id === V3_ACTIVE_SETTINGS_SEC);
    document.getElementById("settingsSectionTitle").textContent = meta ? meta.title_de : "Einstellungen";
    if (V3_ACTIVE_SETTINGS_SEC === "v3_connect") {
      const ducks = (LAST_STATUS && LAST_STATUS.ducks) || [];
      const listEl = document.getElementById("settingsDucksList");
      if (listEl) {
        listEl.innerHTML = ducks.map(d =>
          `<li><span><b>${escHtml(d.name)}</b> · ${escHtml(d.ip || 'Simulation')} ${d.active ? '· <span class="pill ok">Aktiv</span>' : ''}</span>` +
          `<span style="display:flex;gap:6px"><button type="button" class="sm sticker-2" data-action="switch-duck" data-arg="${escHtml(d.duck_id)}">Wechseln</button>` +
          `${ducks.length > 1 ? `<button type="button" class="sm" data-action="delete-duck" data-arg="${escHtml(d.duck_id)}" data-name="${escHtml(d.name)}">✕</button>` : ''}</span></li>`
        ).join("");
      }
    } else if (V3_ACTIVE_SETTINGS_SEC === "v3_providers") {
      refreshLocalModels();
    } else if (V3_ACTIVE_SETTINGS_SEC === "v3_safety") {
      const pr = (LAST_STATUS && LAST_STATUS.priority) || {};
      const pillsEl = document.getElementById("settingsPriorityPills");
      if (pillsEl) {
        pillsEl.innerHTML = (pr.levels || []).map(l => `<span class="pill ${pr.active_priority === l.level ? 'c2' : ''}">${escHtml(l.label_de)}</span>`).join("");
      }
      const clrBtn = document.getElementById("btnSettingsClearEmergency");
      if (clrBtn) clrBtn.style.display = (pr.emergency_latched || pr.emergency_stopped) ? "inline-block" : "none";
    } else if (V3_ACTIVE_SETTINGS_SEC === "v3_diag") {
      const cmdEl = document.getElementById("settingsSshListCmd");
      if (cmdEl) cmdEl.textContent = V3_SETTINGS_BUNDLE.ssh_list_command || "robotctl configure --list --json";
    }
    return;
  }

  body.style.display = "grid";
  const schemaSec = (V3_SETTINGS_BUNDLE.sections || []).find(s => s.id === V3_ACTIVE_SETTINGS_SEC);
  if (!schemaSec) return;
  document.getElementById("settingsSectionTitle").textContent = schemaSec.title_de;
  body.innerHTML = (schemaSec.settings || []).map(st => {
    const tipId = "tip-" + st.key.replace(/[^a-zA-Z0-9_-]/g, "_");
    const isExpert = EXPERT_KEYS.has(st.key);
    const unitStr = st.unit ? ` ${st.unit}` : "";
    const boundsStr = (st.min != null && st.max != null) ? `Bereich: ${st.min}–${st.max}${unitStr} · ` : "";
    const defStr = `Standard: ${String(st.default)}${unitStr}`;
    let ctrlHtml = "";
    if (st.type === "boolean") {
      ctrlHtml = `<label style="display:inline-flex;align-items:center;gap:8px;font-weight:800">
        <input type="checkbox" ${st.value ? 'checked' : ''} data-change-action="save-v3-setting" data-key="${escHtml(st.key)}" data-confirm="${st.safety_confirm ? '1' : '0'}" data-type="boolean">
        ${st.value ? 'Aktiviert' : 'Aus'}
      </label>`;
    } else if (st.type === "enum") {
      ctrlHtml = `<select data-change-action="save-v3-setting" data-key="${escHtml(st.key)}" data-confirm="${st.safety_confirm ? '1' : '0'}" data-type="enum">${(st.options || []).map(o =>
        `<option value="${escHtml(o.value)}" ${String(o.value) === String(st.value) ? 'selected' : ''}>${escHtml(o.label_de)}</option>`
      ).join("")}</select>`;
    } else {
      ctrlHtml = `<div style="display:flex;gap:8px;align-items:center;flex-wrap:wrap">
        <input type="range" min="${st.min}" max="${st.max}" step="${st.step || 1}" value="${st.value}" data-input-action="sync-range-num" data-change-action="save-v3-setting" data-key="${escHtml(st.key)}" data-confirm="${st.safety_confirm ? '1' : '0'}" data-type="number">
        <input type="number" min="${st.min}" max="${st.max}" step="${st.step || 1}" value="${st.value}" style="width:92px" data-change-action="save-v3-setting" data-key="${escHtml(st.key)}" data-confirm="${st.safety_confirm ? '1' : '0'}" data-type="number">
        <span style="font-size:12px;font-weight:800">${escHtml(st.unit || '')}</span>
      </div>`;
    }
    return `<div class="setting-row ${isExpert ? 'expert-only' : ''}">
      <div class="setting-head">
        <div style="display:flex;align-items:center;gap:7px;flex-wrap:wrap">
          <strong>${escHtml(st.label_de)}</strong>
          <button type="button" class="tip-trigger" aria-label="Hilfe zu ${escHtml(st.label_de)}" title="${escHtml(st.description_de)}" data-action="toggle-tip" data-tip-id="${escHtml(tipId)}">?</button>
          <div id="${escHtml(tipId)}" popover="auto" role="tooltip" class="mwg-tip">${escHtml(st.description_de)}<br><small>${escHtml(boundsStr + defStr)}</small></div>
          ${isExpert ? '<span class="pill c3">Experte</span>' : ''}
          ${st.safety_confirm ? '<span class="pill warn">Sicherheitsbestätigung</span>' : ''}
          ${st.requires_restart ? `<span class="pill c1">Neustart: ${escHtml(st.requires_restart)}</span>` : ''}
        </div>
        <button type="button" class="sm" data-action="reset-v3-setting" data-arg="${escHtml(st.key)}" title="Auf Standard zurücksetzen">↺ Reset</button>
      </div>
      <div style="font-size:12px;color:var(--muted)">${escHtml(st.description_de)} · <b>${escHtml(boundsStr + defStr)}</b></div>
      <div class="row" style="margin-top:4px;justify-content:space-between">${ctrlHtml}<span class="mono" style="font-size:11px;color:var(--muted)">${escHtml(st.key)} (${escHtml(st.transport)})</span></div>
      ${st.ssh_command ? `<div class="mono" style="font-size:11.5px;background:var(--surface);padding:5px 8px;border-radius:6px;border:1px solid var(--border)">SSH: ${escHtml(st.ssh_command)}</div>` : ''}
    </div>`;
  }).join("");
}
async function deleteDuck(duckId, name) {
  if (!window.confirm(t("common.confirm_delete_named", "„{name}“ endgültig löschen?", { name: name || duckId }))) return;
  await apiV3Post("/api/v3/ducks/delete", { duck_id: duckId });
  await refreshAllV3();
}
async function saveV3Setting(key, value, needsConfirm) {
  let confirmed = false;
  if (needsConfirm && value === true) {
    confirmed = window.confirm(`Sicherheitsbestätigung: „${key}“ wirklich aktivieren? Bitte stelle sicher, dass genügend freier Platz vorhanden ist.`);
    if (!confirmed) { loadSettingsTab(); return; }
  }
  const r = await apiV3Post("/api/v3/settings/set", { key, value, safety_confirmed: confirmed });
  const fb = document.getElementById("settingsFeedbackBox");
  fb.style.display = "block";
  fb.textContent = r.ok
    ? `✓ ${r.message_de}${r.verified ? ' (Rücklese-verifiziert)' : ''}${r.ssh_command ? ' · SSH: ' + r.ssh_command : ''}`
    : `✕ ${r.message_de || r.error}`;
  if (!r.ok) handleActionError(r);
  loadSettingsTab();
}
async function resetV3Setting(key) {
  const r = await apiV3Post("/api/v3/settings/reset", { key });
  const fb = document.getElementById("settingsFeedbackBox");
  fb.style.display = "block";
  fb.textContent = r.ok ? `↺ Standard wiederhergestellt: ${key} = ${String(r.value)}` : (r.error || "Fehler");
  loadSettingsTab();
}

// ── Onboarding Tutorial (Step 0 Language Picker + 5 Localized Steps) ──
function getTutorialSteps() {
  return [
    {
      isLangStep: true,
      title: t("onboarding.step0_title", "Sprache wählen"),
      body: t("onboarding.step0_subtitle", "Du kannst die Sprache jederzeit in den Einstellungen ändern."),
      tip: t("onboarding.step0_hint", "Gilt für Menüs, Spracherkennung, Sprachausgabe und Offline-Hilfe.")
    },
    {
      title: "1 · " + t("onboarding.step1_title", "Willkommen bei Microduck"),
      body: t("onboarding.step1_body", "Dein Local-First-Begleiter für die Pollen Robotics Microduck. Alle Motoren starten sicher im Ruhe-Modus und der rote STOPP-Knopf ist immer sofort erreichbar."),
      tip: t("help.offline_badge", "Offline verfügbar")
    },
    {
      title: "2 · " + t("onboarding.step2_title", "Ente finden & koppeln"),
      body: t("onboarding.step2_body", "Verbinde Gerät und Microduck mit demselben WLAN, starte die LAN-Suche und scanne den physischen md1:-QR-Setup-Code deines Roboters."),
      tip: "Noise NNpsk0 · Port 9444 / 9443 / 9446",
      shortcut: { label: t("duck_home.connect_duck", "Ente verbinden"), section: "v3_connect" }
    },
    {
      title: "3 · " + t("onboarding.step3_title", "Live-Kamera & Enten-Audio"),
      body: t("onboarding.step3_body", "Nutze die eingebaute Kamera über verschlüsseltes WebRTC (Port 9443). Optional aktiviert die reversible /run-Audio-Brücke (Port 9446) Mikrofon und Lautsprecher der Ente."),
      tip: t("settings.acc_audio", "Audio & Enten-Brücke")
    },
    {
      title: "4 · " + t("onboarding.step4_title", "Lokale oder Cloud-KI wählen"),
      body: t("onboarding.step4_body", "Arbeite 100 % lokal mit Gemma 4 auf dem Gerät oder einem LAN-Server (Ollama, LM Studio) – oder schalte Cloud-Anbieter bewusst per Opt-In frei."),
      tip: "📦 1-Klick Lokale Modelle (Gemma 4 + SFace ONNX) nach Freigabe direkt im KI-Hub verfügbar.",
      shortcut: { label: "📦 Lokale Modelle & " + t("settings.acc_ai", "KI-Modelle & Cloud"), section: "v3_providers", focusId: "localModelDownloaderCard" }
    },
    {
      title: "5 · " + t("onboarding.step5_title", "Sicherheit & erste Schritte"),
      body: t("onboarding.step5_body", "Starte im Ruhe-Modus und teste zuerst Kopfbewegungen, bevor du das begleitete Laufen auf einer freien, ebenen Fläche aktivierst. Viel Spaß!"),
      tip: t("help.center_subtitle", "100 % Offline-Anleitungen und Schritt-für-Schritt-Lösungen für deine Microduck.")
    }
  ];
}
function renderTutorial() {
  const steps = getTutorialSteps();
  const step = steps[ONB_STEP] || steps[0];
  document.getElementById("onbTitle").textContent = step.title;
  document.getElementById("onbBadge").textContent = t("onboarding.step_indicator", "Schritt {current} von {total}", { current: ONB_STEP + 1, total: steps.length });
  document.getElementById("onbBody").textContent = step.body;
  document.getElementById("onbTip").textContent = step.tip;
  const langPicker = document.getElementById("onbLangPicker");
  if (langPicker) langPicker.style.display = step.isLangStep ? "block" : "none";
  document.getElementById("onbDots").innerHTML = steps.map((_, idx) =>
    `<div class="step-dot ${idx === ONB_STEP ? "active" : (idx < ONB_STEP ? "done" : "")}"></div>`
  ).join("");
  document.getElementById("btnOnbPrev").disabled = (ONB_STEP === 0);
  document.getElementById("btnOnbNext").textContent = (ONB_STEP === steps.length - 1)
    ? (t("onboarding.btn_finish", "Loslegen") + " ✓")
    : (t("onboarding.btn_next", "Weiter") + " →");
  const actBtn = document.getElementById("btnOnbAction");
  if (step.shortcut) { actBtn.style.display = "inline-block"; actBtn.textContent = step.shortcut.label; }
  else { actBtn.style.display = "none"; }
}
function openTutorial() { ONB_STEP = 0; renderTutorial(); const d = document.getElementById("onboardingDialog"); if (d && !d.open) d.showModal(); }
function stepTutorial(delta) {
  const steps = getTutorialSteps();
  if (ONB_STEP + delta >= steps.length) { finishTutorial(); return; }
  ONB_STEP = Math.max(0, Math.min(steps.length - 1, ONB_STEP + delta));
  renderTutorial();
}
async function finishTutorial() { const d = document.getElementById("onboardingDialog"); if (d && d.open) d.close(); await api({ op: "onboarding_complete" }); refresh(); }
async function reopenTutorial() { await api({ op: "onboarding_reset" }); openTutorial(); }
function runTutorialShortcut() {
  const steps = getTutorialSteps();
  const step = steps[ONB_STEP];
  const d = document.getElementById("onboardingDialog"); if (d && d.open) d.close();
  api({ op: "onboarding_complete" });
  if (step && step.shortcut) {
    openSettingsSection(step.shortcut.section);
    if (step.shortcut.focusId) {
      setTimeout(() => document.getElementById(step.shortcut.focusId)?.scrollIntoView({ behavior: "smooth", block: "start" }), 120);
    }
  }
}

// ── v4.1 Local Model Downloader (SFace ONNX + Ollama 1-Click Pull) ──
function _stopLocalModelsPoll() {
  if (LOCAL_MODELS_POLL_TIMER) {
    clearInterval(LOCAL_MODELS_POLL_TIMER);
    LOCAL_MODELS_POLL_TIMER = null;
  }
}
function _ensureLocalModelsPoll() {
  if (LOCAL_MODELS_POLL_TIMER) return;
  LOCAL_MODELS_POLL_TIMER = setInterval(() => {
    refreshLocalModels(true);
  }, 1200);
}
async function refreshLocalModels(fromPoll) {
  const r = await apiV3Get("/api/v4/local-models");
  if (!r || !r.ok) {
    if (!fromPoll) handleActionError(r, "Lokale Modelle konnten nicht geladen werden.");
    return;
  }
  renderLocalModels(r);
  const anyDownloading = (r.models || []).some(m => m.downloading);
  if (anyDownloading) {
    LOCAL_MODELS_WAS_DOWNLOADING = true;
    _ensureLocalModelsPoll();
  } else {
    _stopLocalModelsPoll();
    if (LOCAL_MODELS_WAS_DOWNLOADING) {
      LOCAL_MODELS_WAS_DOWNLOADING = false;
      refresh();
      showToast("✓ Lokaler Modell-Download abgeschlossen & eingebunden.", { type: "ok", durationMs: 4200 });
    }
  }
}
function renderLocalModels(data) {
  const rtBox = document.getElementById("localRuntimeBadges");
  const grid = document.getElementById("localModelsGrid");
  const rt = (data && data.runtimes) || {};
  const ol = rt.ollama || {};
  const lm = rt.lm_studio || {};
  if (rtBox) {
    const olCount = (ol.models || []).length;
    const lmCount = (lm.models || []).length;
    rtBox.innerHTML =
      `<span class="pill ${ol.reachable ? "ok" : "warn"}">Ollama (11434): ${ol.reachable ? `Aktiv · ${olCount} Modell(e)` : "Nicht gefunden"}</span>` +
      `<span class="pill ${lm.reachable ? "ok" : "c1"}">LM Studio (1234): ${lm.reachable ? `Aktiv · ${lmCount} Modell(e)` : "Optional"}</span>` +
      (!ol.reachable ? `<a class="btn-link sm" href="https://ollama.com" target="_blank" rel="noopener noreferrer">⬇ Ollama installieren (ollama.com)</a>` : "");
  }
  if (!grid) return;
  const models = (data && data.models) || [];
  grid.innerHTML = models.map(m => {
    const pct = Math.max(0, Math.min(100, Number(m.progress_pct || 0)));
    const badge = m.downloading
      ? `<span class="pill warn">Lädt… ${pct.toFixed(0)} %</span>`
      : (m.installed
          ? `<span class="pill ok">✓ Installiert</span>`
          : `<span class="pill c1">${escHtml(m.size_label || "")}</span>`);
    const recBadge = m.recommended ? `<span class="pill c2">Empfohlen</span>` : "";
    const actionsHtml = m.downloading
      ? `<button type="button" class="stop sm" data-action="cancel-local-model" data-arg="${escHtml(m.id)}">✕ Abbrechen</button>`
      : (m.installed
          ? `<button type="button" class="sm" data-action="delete-local-model" data-arg="${escHtml(m.id)}" data-name="${escHtml(m.name)}">🗑 Entfernen</button>`
          : `<button type="button" class="primary sm" data-action="download-local-model" data-arg="${escHtml(m.id)}">⬇ Laden &amp; einbinden</button>`);
    const progressBar = m.downloading
      ? `<div class="bar" style="margin-top:6px"><div style="width:${pct.toFixed(1)}%"></div></div>`
      : "";
    const errLine = m.error ? `<div style="font-size:11.5px;color:#d91e36;font-weight:700">${escHtml(m.error)}</div>` : "";
    return `<div class="skill-card">
      <div class="skill-card-head">
        <div>
          <strong>${escHtml(m.name)}</strong>
          <div style="font-size:11.5px;color:var(--muted)">${escHtml(m.license || "")} · ${escHtml(m.size_label || "")}</div>
        </div>
        <div style="display:flex;gap:4px;flex-wrap:wrap">${recBadge}${badge}</div>
      </div>
      <div style="font-size:12.5px">${escHtml(m.description_de || "")}</div>
      <div style="font-size:11.5px;color:var(--muted);font-weight:700">${escHtml(m.status_de || "")}</div>
      ${progressBar}${errLine}
      <div class="row" style="margin-top:auto">${actionsHtml}</div>
    </div>`;
  }).join("");
}
async function downloadLocalModel(modelId) {
  const consent = !!document.getElementById("chkLocalModelConsent")?.checked;
  const box = document.getElementById("localModelsStatusBox");
  const r = await apiV3Post("/api/v4/local-models/download", { model_id: modelId, consent_confirmed: consent });
  if (box && r && r.message_de) box.textContent = r.message_de;
  if (!r || !r.ok) {
    handleActionError(r, "Download konnte nicht gestartet werden.");
    return;
  }
  LOCAL_MODELS_WAS_DOWNLOADING = true;
  showToast("⬇ " + (r.message_de || "Download gestartet."), { type: "info", durationMs: 3200 });
  _ensureLocalModelsPoll();
  refreshLocalModels(true);
}
async function cancelLocalModel(modelId) {
  const r = await apiV3Post("/api/v4/local-models/cancel", { model_id: modelId });
  const box = document.getElementById("localModelsStatusBox");
  if (box && r && r.message_de) box.textContent = r.message_de;
  refreshLocalModels(true);
}
async function deleteLocalModel(modelId, name) {
  if (!window.confirm(t("common.confirm_delete_named", "„{name}“ endgültig löschen?", { name: name || modelId }))) return;
  const r = await apiV3Post("/api/v4/local-models/delete", { model_id: modelId });
  const box = document.getElementById("localModelsStatusBox");
  if (box && r && r.message_de) box.textContent = r.message_de;
  if (!r || !r.ok) handleActionError(r, "Modell konnte nicht entfernt werden.");
  else showToast("🗑 " + (r.message_de || "Modell entfernt."), { type: "ok", durationMs: 3000 });
  refreshLocalModels(true);
}

function applyTheme(theme) {
  CURRENT_THEME = (theme === "sketchbook") ? "sketchbook" : "memphis";
  try { localStorage.setItem("microduck_theme", CURRENT_THEME); } catch {}
  document.body.classList.toggle("theme-memphis", CURRENT_THEME === "memphis");
  document.body.classList.toggle("theme-sketchbook", CURRENT_THEME === "sketchbook");
  const btn = document.getElementById("btnTheme");
  if (btn) btn.textContent = CURRENT_THEME === "memphis" ? "🎨 Memphis" : "🎨 Sketchbook";
}
function toggleTheme() { applyTheme(CURRENT_THEME === "memphis" ? "sketchbook" : "memphis"); }
function toggleMoodPanel() { const el = document.getElementById("moodExpand"); if (el) el.style.display = (el.style.display === "none") ? "block" : "none"; }

// ── Atari Joystick ──
let JOY_DRIVE = false, JOY_DRAGGING = false, JOY_LAST_MS = 0;
function setJoyMode(drive) {
  JOY_DRIVE = !!drive;
  document.getElementById("joyModeHead").className = JOY_DRIVE ? "sm" : "primary sm";
  document.getElementById("joyModeDrive").className = JOY_DRIVE ? "sticker-3 sm" : "sm";
  document.getElementById("joyStatus").textContent = JOY_DRIVE ? "Fahr-Modus aktiv (Stufe 3 · Loslassen = Halt)" : "Kopf-Modus aktiv (Stufe 2)";
}
function drawAtari(kx, ky) {
  const cv = document.getElementById("atariCanvas"); if (!cv) return;
  const ctx = cv.getContext("2d"), w = cv.width, h = cv.height, cx = w / 2, cy = h / 2;
  ctx.clearRect(0, 0, w, h);
  ctx.fillStyle = "#1a1a22"; ctx.beginPath(); ctx.roundRect(4, 4, w - 8, h - 8, 22); ctx.fill();
  ctx.strokeStyle = "#ff7a2f"; ctx.lineWidth = 4; ctx.beginPath(); ctx.roundRect(14, 14, w - 28, h - 28, 16); ctx.stroke();
  ctx.fillStyle = "#ffd23f";
  [[cx, 20, cx - 9, 33, cx + 9, 33], [cx, h - 20, cx - 9, h - 33, cx + 9, h - 33], [20, cy, 33, cy - 9, 33, cy + 9], [w - 20, cy, w - 33, cy - 9, w - 33, cy + 9]].forEach(p => {
    ctx.beginPath(); ctx.moveTo(p[0], p[1]); ctx.lineTo(p[2], p[3]); ctx.lineTo(p[4], p[5]); ctx.closePath(); ctx.fill();
  });
  ctx.fillStyle = "#2b2b36"; ctx.beginPath(); ctx.arc(cx, cy, w * 0.27, 0, Math.PI * 2); ctx.fill();
  ctx.strokeStyle = "#101016"; ctx.lineWidth = 3;
  ctx.beginPath(); ctx.arc(cx, cy, w * 0.21, 0, Math.PI * 2); ctx.stroke();
  ctx.beginPath(); ctx.arc(cx, cy, w * 0.14, 0, Math.PI * 2); ctx.stroke();
  const tx = cx + kx, ty = cy + ky;
  ctx.strokeStyle = "#0a0a0e"; ctx.lineWidth = 18; ctx.lineCap = "round";
  ctx.beginPath(); ctx.moveTo(cx, cy); ctx.lineTo(tx, ty); ctx.stroke();
  ctx.fillStyle = "#14141a"; ctx.beginPath(); ctx.arc(tx, ty, 28, 0, Math.PI * 2); ctx.fill();
  ctx.strokeStyle = "#383846"; ctx.lineWidth = 3; ctx.stroke();
  ctx.fillStyle = "#e11d48"; ctx.beginPath(); ctx.arc(tx, ty, 16, 0, Math.PI * 2); ctx.fill();
  ctx.fillStyle = "rgba(255,255,255,.55)"; ctx.beginPath(); ctx.arc(tx - 5, ty - 5, 5, 0, Math.PI * 2); ctx.fill();
}
(function initAtari() {
  const cv = document.getElementById("atariCanvas"); if (!cv) return;
  const maxR = cv.width * 0.27;
  function moveFromEvent(e) {
    const r = cv.getBoundingClientRect();
    let dx = (e.clientX - r.left) - cv.width / 2, dy = (e.clientY - r.top) - cv.height / 2;
    const d = Math.hypot(dx, dy);
    if (d > maxR) { dx = dx / d * maxR; dy = dy / d * maxR; }
    drawAtari(dx, dy);
    const now = Date.now();
    if (now - JOY_LAST_MS >= 100) {
      JOY_LAST_MS = now;
      const nx = +(dx / maxR).toFixed(2), ny = +(-dy / maxR).toFixed(2);
      if (JOY_DRIVE) teleop("move", { vx: +(ny * 0.22).toFixed(2), vyaw: +(-nx * 0.65).toFixed(2) });
      else teleop("head", { pitch: +(ny * 0.45).toFixed(2), yaw: +(-nx * 0.70).toFixed(2) });
    }
  }
  cv.addEventListener("pointerdown", e => { JOY_DRAGGING = true; cv.setPointerCapture(e.pointerId); moveFromEvent(e); });
  cv.addEventListener("pointermove", e => { if (JOY_DRAGGING) moveFromEvent(e); });
  function release() { if (!JOY_DRAGGING) return; JOY_DRAGGING = false; drawAtari(0, 0); if (JOY_DRIVE) teleop("move", { vx: 0, vyaw: 0 }); }
  cv.addEventListener("pointerup", release); cv.addEventListener("pointercancel", release);
  drawAtari(0, 0);
})();

// ── Connection Center, QR, Ports, SSH, Providers ──
async function runDiscoverDucks() {
  document.getElementById("discoverStatus").textContent = "Suche Microducks im WLAN (mDNS + /24-Scan)…";
  const r = await api({ op: "discover_ducks" });
  document.getElementById("discoverStatus").textContent = r.message_de || "Suche abgeschlossen.";
  document.getElementById("discoveredDucksList").innerHTML = (r.ducks || []).map(d =>
    `<li><span><b>${escHtml(d.name)}</b> · ${escHtml(d.ip)} (9444:${d.ports["9444"] ? "✓" : "–"} · 9443:${d.ports["9443"] ? "✓" : "–"} · 9446:${d.ports["9446"] ? "✓" : "–"})</span>` +
    `<button type="button" class="sticker-2 sm" data-action="pick-duck" data-name="${escHtml(d.name)}" data-ip="${escHtml(d.ip)}">Übernehmen</button></li>`
  ).join("");
}
function pickDuck(name, ip) { document.getElementById("duckName").value = name; document.getElementById("duckIp").value = ip; runProbePorts(false); }
async function toggleQrWebcam() {
  const vid = document.getElementById("qrVideo"), snapBtn = document.getElementById("btnQrSnap");
  if (QR_STREAM) { stopQrWebcam(); return; }
  if (!navigator.mediaDevices || !navigator.mediaDevices.getUserMedia) { document.getElementById("qrStatus").textContent = "Webcam nicht verfügbar."; return; }
  try {
    QR_STREAM = await navigator.mediaDevices.getUserMedia({ video: { facingMode: "environment" } });
    vid.srcObject = QR_STREAM; vid.style.display = "block"; snapBtn.style.display = "inline-block";
    document.getElementById("btnQrCam").textContent = "Webcam stoppen";
  } catch (e) { document.getElementById("qrStatus").textContent = "Webcam-Zugriff verweigert: " + e.message; }
}
function stopQrWebcam() {
  if (QR_STREAM) { QR_STREAM.getTracks().forEach(tr => tr.stop()); QR_STREAM = null; }
  const vid = document.getElementById("qrVideo"); if (vid) { vid.srcObject = null; vid.style.display = "none"; }
  const snapBtn = document.getElementById("btnQrSnap"); if (snapBtn) snapBtn.style.display = "none";
  const camBtn = document.getElementById("btnQrCam"); if (camBtn) camBtn.textContent = "📷 Webcam starten";
}
async function snapQrWebcam() {
  const vid = document.getElementById("qrVideo"); if (!QR_STREAM || !vid.videoWidth) return;
  const cv = document.createElement("canvas"); cv.width = vid.videoWidth; cv.height = vid.videoHeight;
  cv.getContext("2d").drawImage(vid, 0, 0);
  await sendQrFrame(cv.toDataURL("image/jpeg", 0.9).split(",")[1]);
}
async function decodeQrPhotoFile(inp) { const f = (inp.files || [])[0]; if (!f) return; const p = await fileToRamPayloads(f); inp.value = ""; await sendQrFrame(p.imageB64); }
async function sendQrFrame(imageB64) {
  const r = await api({ op: "decode_qr_frame", image_b64: imageB64 });
  document.getElementById("qrStatus").textContent = r.message_de || r.error || "";
  if (r.ok && r.canonical_code) {
    document.getElementById("setupCodeInput").value = r.canonical_code;
    if (r.robot_id && !document.getElementById("duckName").value) document.getElementById("duckName").value = r.robot_id;
    stopQrWebcam();
  }
}
async function savePairing(verify) {
  const code = document.getElementById("setupCodeInput").value, ip = document.getElementById("duckIp").value, name = document.getElementById("duckName").value;
  const r = await api({ op: "save_pairing", setup_code: code, robot_ip: ip, robot_name: name, verify });
  document.getElementById("setupCodeInput").value = "";
  document.getElementById("qrStatus").textContent = r.ok ? (r.message_de + (r.lane_9444 ? " · " + r.lane_9444.message_de : "")) : (r.error || "Fehler");
  refresh();
}
function setPortBadge(port, open, latency, noiseRes) {
  const badge = document.getElementById("portBadge" + port), meta = document.getElementById("portMeta" + port);
  if (!badge) return;
  if (noiseRes && noiseRes.ok) { badge.className = "pill ok"; badge.textContent = `Noise OK (${noiseRes.latency_ms} ms)`; meta.textContent = noiseRes.message_de; }
  else if (open) { badge.className = "pill ok"; badge.textContent = `Offen (${latency} ms)`; if (noiseRes && !noiseRes.ok) { badge.className = "pill err"; meta.textContent = noiseRes.message_de; } }
  else { badge.className = "pill err"; badge.textContent = "Geschlossen"; }
}
async function runProbePorts(verifyNoise) {
  const ip = document.getElementById("duckIp").value;
  const r = await api({ op: "probe_ports", robot_ip: ip, verify_noise: verifyNoise });
  if (r.ports) {
    if (r.ports["9444"]) setPortBadge("9444", r.ports["9444"].open, r.ports["9444"].latency_ms, r.noise_9444);
    if (r.ports["9443"]) setPortBadge("9443", r.ports["9443"].open, r.ports["9443"].latency_ms, null);
    if (r.ports["9446"]) {
      setPortBadge("9446", r.ports["9446"].open, r.ports["9446"].latency_ms, r.noise_9446);
      const b9446 = document.getElementById("sshPort9446Badge");
      if (b9446) {
        b9446.className = r.ports["9446"].open ? "pill ok" : "pill err";
        b9446.textContent = r.ports["9446"].open ? `Port 9446: Aktiv (${r.ports["9446"].latency_ms} ms)` : "Port 9446: Inaktiv";
      }
    }
  }
  const hints = (r.hints_de || []).map(h => "• " + h).join("\n");
  document.getElementById("portHintsBox").textContent = (r.summary_de || "") + (hints ? "\n" + hints : "");
  document.getElementById("portHintsBox").style.whiteSpace = "pre-line";
}
function _handleSshResultUi(r) {
  const statusEl = document.getElementById("sshStatus");
  const fpBox = document.getElementById("sshFpChangedBox");
  const fpTxt = document.getElementById("sshFpChangedText");
  const adv = document.getElementById("sshAdvancedDetails");
  const b9446 = document.getElementById("sshPort9446Badge");

  if (statusEl) statusEl.textContent = r.message_de || r.error || "";
  if (fpBox) fpBox.style.display = "none";

  if (r.ok) {
    if (b9446) {
      b9446.className = "pill ok";
      b9446.textContent = `Port 9446: Aktiv (${r.persistence_mode === "persistent" ? "Dauerhaft" : "RAM"})`;
    }
    if (r.fingerprint && document.getElementById("sshFingerprint")) {
      document.getElementById("sshFingerprint").value = r.fingerprint;
    }
    showToast("✓ " + (r.message_de || "Enten-Audio erfolgreich eingerichtet!"), { type: "ok", durationMs: 5500 });
    runProbePorts(false);
    refresh();
    return;
  }

  if (r.reason === "fingerprint_changed" && fpBox && fpTxt) {
    fpTxt.textContent = r.message_de || "Der SSH-Fingerabdruck der Ente hat sich geändert.";
    fpBox.style.display = "block";
    showToast("🔑 SSH-Schlüssel geändert — bitte im Assistenten bestätigen.", { type: "warn", durationMs: 6500 });
    return;
  }

  if (r.needs_custom_password && adv) {
    adv.open = true;
    setTimeout(() => document.getElementById("sshPass")?.focus(), 80);
    showToast("🔐 Geändertes SSH-Passwort benötigt — Bereich „Erweitert“ wurde geöffnet.", { type: "warn", durationMs: 6500 });
    return;
  }

  handleActionError(r, "SSH-Audio-Bridge Vorgang fehlgeschlagen.");
}
async function runSshPoll22() {
  const r = await api({ op: "ssh_poll_port22", robot_ip: document.getElementById("duckIp").value });
  const b = document.getElementById("sshPort22Badge");
  if (b) {
    b.className = r.port_22_open ? "pill ok" : "pill err";
    b.textContent = r.port_22_open ? `Port 22: Offen (${r.latency_ms} ms)` : "Port 22: Geschlossen";
  }
  const st = document.getElementById("sshStatus");
  if (st) st.textContent = r.message_de || "";
}
async function runSshFingerprint() {
  const r = await api({ op: "ssh_fingerprint", robot_ip: document.getElementById("duckIp").value });
  if (r.ok && r.fingerprint) document.getElementById("sshFingerprint").value = r.fingerprint;
  const st = document.getElementById("sshStatus");
  if (st) st.textContent = r.message_de || "";
}
async function runSshAutoInstall(acceptChangedFp) {
  const ip = document.getElementById("duckIp").value;
  const username = (document.getElementById("sshUser")?.value || "microduck").trim();
  const password = document.getElementById("sshPass")?.value || "";
  const binary_path = document.getElementById("sshBinPath")?.value || "";
  if (document.getElementById("sshPass")) document.getElementById("sshPass").value = "";
  const st = document.getElementById("sshStatus");
  if (st) st.textContent = "⏳ Richte Enten-Audio vollautomatisch ein (SSH-Schlüssel, Upload, --self-test, Port 9446 & Test-Ton)…";
  const r = await api({
    op: acceptChangedFp ? "ssh_accept_changed_fingerprint" : "ssh_auto_setup_audio",
    robot_ip: ip,
    username,
    password,
    binary_path
  });
  _handleSshResultUi(r);
}
async function runSshInstall() {
  const ip = document.getElementById("duckIp").value;
  const username = (document.getElementById("sshUser")?.value || "microduck").trim();
  const password = document.getElementById("sshPass")?.value || "";
  const expected_fingerprint = document.getElementById("sshFingerprint")?.value || "";
  const binary_path = document.getElementById("sshBinPath")?.value || "";
  if (document.getElementById("sshPass")) document.getElementById("sshPass").value = "";
  const st = document.getElementById("sshStatus");
  if (st) st.textContent = "⏳ Installiere Audio-Bridge…";
  const r = await api({ op: "ssh_install_bridge", robot_ip: ip, username, password, expected_fingerprint, binary_path });
  _handleSshResultUi(r);
}
async function runSshUninstall() {
  const ip = document.getElementById("duckIp").value;
  const username = (document.getElementById("sshUser")?.value || "microduck").trim();
  const password = document.getElementById("sshPass")?.value || "";
  const expected_fingerprint = document.getElementById("sshFingerprint")?.value || "";
  if (document.getElementById("sshPass")) document.getElementById("sshPass").value = "";
  const r = await api({ op: "ssh_uninstall_bridge", robot_ip: ip, username, password, expected_fingerprint });
  const st = document.getElementById("sshStatus");
  if (st) st.textContent = r.message_de || "";
  if (r.ok) {
    const b9446 = document.getElementById("sshPort9446Badge");
    if (b9446) { b9446.className = "pill warn"; b9446.textContent = "Port 9446: Entfernt"; }
    showToast("🗑 " + (r.message_de || "Audio-Bridge entfernt."), { type: "ok", durationMs: 4000 });
    runProbePorts(false);
  } else {
    handleActionError(r, "Entfernen der Audio-Bridge fehlgeschlagen.");
  }
}
async function runTestDuckSpeaker() {
  const ip = document.getElementById("duckIp")?.value || "";
  showToast("🔊 Sende Test-Ton an Enten-Lautsprecher (Port 9446)…", { type: "info", durationMs: 2500 });
  const r = await apiV3Post("/api/v4/audio/test-duck-speaker", { robot_ip: ip });
  const st = document.getElementById("sshStatus");
  if (st && r.message_de) st.textContent = r.message_de;
  if (r.ok && r.played_on_duck) {
    const b9446 = document.getElementById("sshPort9446Badge");
    if (b9446) { b9446.className = "pill ok"; b9446.textContent = `Port 9446: OK (${r.latency_ms} ms)`; }
    showToast("🔊 " + (r.message_de || "Test-Ton auf der Ente abgespielt!"), { type: "ok", durationMs: 4200 });
  } else {
    handleActionError(r, "Test-Ton konnte nicht auf der Ente abgespielt werden.");
  }
}

const FALLBACK_SUGGESTIONS = {
  local_lan: ["ollama", "gemma4:e4b", "llama3.2", "MiniCPM-o-5_5"],
  gemini: ["gemini-3.8-flash", "gemini-4-neon", "gemini-4-carbon", "gemini-live-1"],
  openai: ["gpt-6.1-terra", "gpt-6.2-sol", "gpt-6-luna", "gpt-realtime-2.1"],
  anthropic: ["claude-sonnet-4-20250514", "claude-3-7-sonnet-latest", "claude-3-5-haiku-latest"],
  openrouter: ["anthropic/claude-sonnet-4", "google/gemini-2.5-flash", "openai/gpt-4o-mini"],
  groq: ["llama-3.3-70b-versatile", "meta-llama/llama-4-scout-17b-16e-instruct", "whisper-large-v3-turbo"],
  mistral: ["mistral-small-latest", "pixtral-large-latest", "mistral-large-latest"]
};
function onHubProviderChange() {
  if (!LAST_STATUS) return;
  const prov = document.getElementById("hubProvider").value;
  const meta = (LAST_STATUS.provider_registry || {})[prov] || {};
  const cfg = (LAST_STATUS.provider_configs_v2 || {})[prov] || {};
  document.getElementById("hubBaseUrl").value = cfg.base_url || meta.default_base_url || "";
  document.getElementById("hubProviderNotes").textContent = meta.notes || "";
  const sec = LAST_STATUS.secrets || {};
  document.getElementById("hubKeyStatus").textContent = sec[prov + "_configured"]
    ? `DPAPI-Tresor: Gespeichert (${sec[prov + "_masked"] || ""})`
    : (meta.requires_key ? "DPAPI-Tresor: Noch kein API-Key hinterlegt" : "Kein API-Key zwingend erforderlich");
}
async function saveProviderCfg() {
  const provider = document.getElementById("hubProvider").value, base_url = document.getElementById("hubBaseUrl").value;
  const r = await api({ op: "save_provider_config", provider, base_url, enabled: true });
  document.getElementById("hubTestResult").textContent = r.ok ? `Konfiguration für ${provider} gespeichert.` : (r.error || "Fehler");
  refresh();
}
async function saveHubKey() {
  const provider = document.getElementById("hubProvider").value, el = document.getElementById("hubApiKey");
  const r = await api({ op: "save_api_key", provider, api_key: el.value }); el.value = "";
  document.getElementById("hubTestResult").textContent = r.ok ? `API-Key für ${provider} im Windows-DPAPI-Tresor gesichert.` : (r.error || "Fehler");
  refresh();
}
async function runFetchProviderModels() {
  const provider = document.getElementById("hubProvider").value, base_url = document.getElementById("hubBaseUrl").value;
  const r = await api({ op: "fetch_models", provider, base_url });
  document.getElementById("hubTestResult").textContent = r.ok ? r.message_de : (r.message_de || r.error || "Fehler");
  await refresh();
}
function populateRouteModelSelect(role) {
  if (!LAST_STATUS) return;
  const provSel = document.getElementById(role === "vision" ? "routeVisionProv" : "routeChatProv");
  const modSel = document.getElementById(role === "vision" ? "routeVisionModel" : "routeChatModel");
  const prov = provSel.value;
  const cached = (LAST_STATUS.discovered_models_cache || {})[prov] || [];
  let items = cached;
  if (role === "vision" && cached.length) {
    const visOnly = cached.filter(m => m.supports_vision || m.category === "vision" || m.category === "realtime_audio");
    if (visOnly.length) items = visOnly;
  }
  const rc = LAST_STATUS.routing_config_v2 || {};
  const activeRef = role === "vision" ? (rc.vision_model || {}) : (rc.voice_chat_model || {});
  const opts = [], seen = new Set();
  for (const m of items) { seen.add(m.model_id); opts.push({ id: m.model_id, label: m.display_name || m.model_id }); }
  for (const mid of (FALLBACK_SUGGESTIONS[prov] || [])) { if (!seen.has(mid)) { seen.add(mid); opts.push({ id: mid, label: mid }); } }
  if (activeRef.provider === prov && activeRef.model_id && !seen.has(activeRef.model_id)) opts.unshift({ id: activeRef.model_id, label: activeRef.model_id });
  modSel.innerHTML = opts.map(o => `<option value="${escHtml(o.id)}" ${o.id === activeRef.model_id ? "selected" : ""}>${escHtml(o.label)}</option>`).join("");
}
async function saveRoutingV2() {
  const cProv = document.getElementById("routeChatProv").value, cMod = document.getElementById("routeChatCustom").value.trim() || document.getElementById("routeChatModel").value;
  const vProv = document.getElementById("routeVisionProv").value, vMod = document.getElementById("routeVisionCustom").value.trim() || document.getElementById("routeVisionModel").value;
  const bridge = document.getElementById("routeVisionBridge").value;
  const r = await api({
    op: "set_routing",
    voice_chat_model: { provider: cProv, model_id: cMod, label: `${cProv} · ${cMod}` },
    vision_model: { provider: vProv, model_id: vMod, label: `${vProv} · ${vMod}`, supports_vision: true },
    live_vision_bridge_mode: bridge
  });
  document.getElementById("routeChatCustom").value = ""; document.getElementById("routeVisionCustom").value = "";
  document.getElementById("routingSummary").textContent = r.ok ? "Routing gespeichert!" : (r.error || "Fehler");
  refresh();
}

async function refreshAllV3() {
  await refresh();
  await loadInstalledSkills();
  if (document.getElementById("tab-einstellungen")?.classList.contains("visible")) loadSettingsTab();
  if (document.getElementById("tab-controller")?.classList.contains("visible")) loadPadBindingsAndProfiles();
  if (document.getElementById("tab-skills")?.classList.contains("visible")) loadSkillCatalog(false);
}

async function refresh() {
  const s = await apiV3Get("/api/status");
  if (!s || s.ok === false || s.network_error || !s.pet) return;
  LAST_STATUS = s;
  const wantedLang = detectInitialLanguage(s.app_language);
  if (wantedLang !== I18N_LOADED_LANG) {
    loadI18n(wantedLang);
  }
  document.body.classList.toggle("dev", !!s.dev_mode);
  document.getElementById("simBanner").style.display = s.simulated ? "block" : "none";
  document.getElementById("cloudBanner").style.display = s.privacy.cloud_active ? "block" : "none";
  document.getElementById("pillBattery").textContent = (s.battery_pct ?? "?") + " %";
  document.getElementById("pillModel").textContent = s.model.is_cloud ? ("Gespräch: " + s.model.provider) : "Gespräch: Lokal";
  document.getElementById("pillVision").textContent = "Sehen: " + (s.model.vision_provider === "local_lan" ? "Lokal" : s.model.vision_provider);
  document.getElementById("subline").textContent = `${s.robot_name} · ${s.model.model_name}`;
  document.getElementById("moodPill").textContent = `Stimmung: ${s.pet.mood} ▾`;
  document.getElementById("posturePill").textContent = `Haltung: ${s.posture}`;
  document.getElementById("levelPill").textContent = `Stufe ${s.operating_level}`;

  const sw = document.getElementById("duckSwitcher");
  sw.innerHTML = (s.ducks || []).map(d =>
    `<option value="${escHtml(d.duck_id)}" ${d.active ? "selected" : ""}>🦆 ${escHtml(d.name)}${d.ip ? ' (' + escHtml(d.ip) + ')' : ''}</option>`
  ).join("");

  const pr = s.priority || {};
  const isEmerg = !!(pr.emergency_latched || pr.emergency_stopped);
  const prPill = document.getElementById("pillPriority");
  prPill.textContent = "Priorität: " + (pr.active_label_de || "Frei");
  prPill.className = "pill " + (isEmerg ? "err" : (pr.manual_lock_active ? "warn" : "ok"));
  const emergBanner = document.getElementById("emergencyLatchBanner");
  if (emergBanner) emergBanner.classList.toggle("visible-flex", isEmerg);
  const emergHdrBtn = document.getElementById("btnClearEmergencyHeader");
  if (emergHdrBtn) emergHdrBtn.style.display = isEmerg ? "inline-block" : "none";

  const cap = s.capabilities || {};
  document.getElementById("capApiPill").textContent = `Firmware API ${cap.model_api || 1}${cap.supports_mouth_v1 ? ' · Mund-v1' : ''}`;
  document.getElementById("capSummaryBox").textContent =
    `Firmware: ${cap.firmware_version || '?'} · Modus: ${cap.mode || 'walk'} · Lautstärke: ${cap.volume ?? 80} % · ` +
    `Detektoren: ${(cap.detectors || []).join(', ') || 'keine'} · Priorität: ${pr.active_label_de || 'Frei'}`;

  const att = s.attention || {};
  ["off", "look_at_me", "watch_people", "watch_ducks", "watch_all", "follow_me"].forEach(m => {
    const b = document.getElementById("att-" + m);
    if (b) b.classList.toggle("tab-active", att.mode === m);
  });
  document.getElementById("overlayModePill").textContent = "Aufmerksamkeit: " + (att.label_de || "Aus");
  renderTrackingOverlay(s.native_follow, att);

  const tilt = s.pet.mood === "Neugierig" ? "rotate(-9deg)" : (s.pet.mood === "Verspielt" ? "rotate(8deg) scale(1.06)" : "rotate(0deg)");
  document.getElementById("duckSvg").style.transform = tilt;

  document.getElementById("levelSel").value = String(s.operating_level);
  document.getElementById("btnMic").className = s.sensors.mic_enabled ? "sticker-2 sm" : "sm";
  document.getElementById("btnCam").className = s.sensors.camera_enabled ? "sticker-2 sm" : "sm";
  document.getElementById("btnSpk").className = s.sensors.speech_enabled ? "sticker-2 sm" : "sm";
  document.getElementById("chkDev").checked = !!s.dev_mode;
  document.getElementById("chkPersonRec").checked = s.privacy.person_recognition_enabled;
  document.getElementById("chkGuest").checked = s.privacy.guest_mode;
  document.getElementById("chkAllowCloud").checked = s.model.allow_cloud;

  if (s.robot_ip && !document.getElementById("duckIp").value) document.getElementById("duckIp").value = s.robot_ip;
  if (s.robot_name && !s.simulated && !document.getElementById("duckName").value) document.getElementById("duckName").value = s.robot_name;
  const scBadge = document.getElementById("setupCodeBadge");
  scBadge.className = s.secrets.robot_setup_code_configured ? "pill ok" : "pill warn";
  scBadge.textContent = s.secrets.robot_setup_code_configured ? "Setup-Code: Im DPAPI-Tresor gespeichert ✓" : "Setup-Code: Noch nicht gespeichert";
  const sshKeyBadge = document.getElementById("sshKeyStatusBadge");
  if (sshKeyBadge) {
    const binOk = !!s.default_ssh_binary_found;
    const fpOk = !!s.pinned_ssh_fingerprint_present;
    sshKeyBadge.className = (binOk && fpOk) ? "pill ok" : (binOk ? "pill c1" : "pill warn");
    sshKeyBadge.textContent = fpOk
      ? "SSH-Schlüssel: Automatisch erkannt & gespeichert ✓"
      : (binOk ? "SSH-Schlüssel: Auto-TOFU & Binary bereit" : "SSH-Binary nicht gefunden");
  }

  const rc = s.routing_config_v2 || {};
  ["routeChatProv", "routeVisionProv"].forEach(id => {
    const el = document.getElementById(id);
    if (!el.options.length) el.innerHTML = NETWORK_PROVIDERS.map(p => `<option value="${p}">${p}</option>`).join("");
  });
  if (rc.voice_chat_model) document.getElementById("routeChatProv").value = rc.voice_chat_model.provider;
  if (rc.vision_model) document.getElementById("routeVisionProv").value = rc.vision_model.provider;
  if (rc.live_vision_bridge_mode) document.getElementById("routeVisionBridge").value = rc.live_vision_bridge_mode;
  populateRouteModelSelect("chat");
  populateRouteModelSelect("vision");
  onHubProviderChange();
  if (rc.voice_chat_model && rc.vision_model) {
    document.getElementById("routingSummary").textContent =
      `Aktiv · Gespräch: ${rc.voice_chat_model.provider}/${rc.voice_chat_model.model_id} · Sehen: ${rc.vision_model.provider}/${rc.vision_model.model_id}`;
  }

  const labels = [
    ["Neugier", s.pet.curiosity], ["Aufmerksamkeit", s.pet.attention], ["Energie", s.pet.energy],
    ["Spieltrieb", s.pet.playfulness], ["Vertrautheit", s.pet.familiarity], ["Langeweile", s.pet.boredom],
    ["Unsicherheit", s.pet.uncertainty], ["Stimmung", s.pet.valence], ["Müdigkeit", s.pet.fatigue]
  ];
  document.getElementById("stateMeters").innerHTML = labels.map(([n, v]) =>
    `<div class="meter">${n} (${Math.round((v || 0) * 100)}%)<div class="bar"><div style="width:${Math.round((v || 0) * 100)}%"></div></div></div>`
  ).join("");
  document.getElementById("visionInfo").textContent = `Kamera: ${s.sensors.camera_enabled ? "AN" : "AUS"} · Verdeckt: ${s.sensors.camera_covered ? "JA" : "NEIN"}`;
  document.getElementById("routineList").innerHTML = s.routines.map(r =>
    `<li><span><b>${escHtml(r.trigger_phrase)}</b> → ${escHtml(r.actions.join(", "))}</span><button type="button" class="sm" data-action="delete-routine" data-arg="${escHtml(r.id)}" data-name="${escHtml(r.trigger_phrase)}">✕</button></li>`
  ).join("");
  document.getElementById("objList").innerHTML = s.objects.map(o =>
    `<li><span><b>${escHtml(o.label)}</b> [${escHtml(o.category)}]</span><button type="button" class="sm" data-action="delete-object" data-arg="${escHtml(o.id)}" data-name="${escHtml(o.label)}">✕</button></li>`
  ).join("");
  document.getElementById("memList").innerHTML = s.memories.map(m =>
    `<li><span><b>[${escHtml(m.kind)}]</b> ${escHtml(m.content)}</span><button type="button" class="sm" data-action="delete-memory" data-arg="${escHtml(m.id)}">✕</button></li>`
  ).join("");
  document.getElementById("personList").innerHTML = s.persons.map(p =>
    `<li><span>★ <b>${escHtml(p.display_name)}</b> (${p.vectors_count} Vektoren · lokal)</span><button type="button" class="sm" data-action="delete-person" data-arg="${escHtml(p.id)}" data-name="${escHtml(p.display_name)}">✕</button></li>`
  ).join("");
  document.getElementById("liveStatus").textContent = s.live.status;
  document.getElementById("btnLiveStop").style.display = s.live.active ? "inline-block" : "none";
  document.getElementById("lastDecision").textContent = "Letzte Entscheidung: " + s.last_decision;
  document.getElementById("devMeta").textContent = `Letzter Modellaufruf: ${JSON.stringify(s.model.last_meta)}`;
  document.getElementById("eventLog").textContent = s.events.map(e => `[${e.kind}] ${e.msg}`).join("\n");

  if (s.v4) renderV4Companion(s.v4);
  if (!s.onboarding_completed && !ONB_AUTO_SHOWN) { ONB_AUTO_SHOWN = true; openTutorial(); }
}

async function sendStop() {
  stopLive();
  const r = await api({ op: "stop" });
  const msg = r.reply || t("safety.stop_sent", "Not-STOPP gesendet – Motoren deaktiviert.");
  document.getElementById("replyBox").textContent = "„" + msg + "“";
  showToast("⛔ " + msg, { type: "err", actionLabel: "🔓 Not-Halt aufheben", onAction: () => clearEmergencyStop(), durationMs: 7000 });
  refresh();
}
async function sendUtterance(txt) {
  if (LIVE_RUNNING) {
    const lr = await api({ op: "live_text", text: txt });
    if (!lr.ok) handleActionError(lr);
    return;
  }
  const r = await api({ op: "utterance", text: txt });
  if (r.reply) document.getElementById("replyBox").textContent = "„" + r.reply + "“";
  if (!r.ok) handleActionError(r);
  refresh();
}
function sendInput() { const i = document.getElementById("uttInput"); if (i && i.value.trim()) { sendUtterance(i.value); i.value = ""; } }
async function runSkill(s) {
  const r = await api({ op: "builtin_skill", skill: s });
  if (r.reply) document.getElementById("replyBox").textContent = "„" + r.reply + "“";
  if (!r.ok) handleActionError(r);
  else if (r.reply) showToast("▶ " + r.reply, { type: "ok", durationMs: 2600 });
  refresh();
}
async function teleop(kind, extra) {
  const r = await api({ op: "teleop", kind, ...extra });
  if (r.reply) document.getElementById("replyBox").textContent = "„" + r.reply + "“";
  if (!r.ok) handleActionError(r);
  refresh();
}
function toggleSensor(f) { if (!LAST_STATUS) return; const cur = f === "dev_mode" ? LAST_STATUS.dev_mode : LAST_STATUS.sensors[f]; api({ op: "toggle", field: f, value: !cur }).then(refresh); }
function toggleBool(f, v) { api({ op: "toggle", field: f, value: v }).then(refresh); }
async function applyLevel() {
  const lvl = Number(document.getElementById("levelSel").value), ok = document.getElementById("chkFloor").checked;
  const r = await api({ op: "set_level", level: lvl, floor_confirmed: ok, gamepad_ready: ok });
  const msg = r.message || r.error || "";
  if (msg) document.getElementById("replyBox").textContent = "„" + msg + "“";
  if (!r.ok) handleActionError(r);
  else showToast("🛡 " + msg, { type: "ok", durationMs: 3200 });
  refresh();
}
function handover(a) { api({ op: "handover", action: a }).then(refresh); }
async function proposeRoutine() {
  const p = document.getElementById("rPhrase").value, acts = document.getElementById("rActions").value.split(",").map(s => s.trim()).filter(Boolean);
  const r = await api({ op: "propose_routine", trigger_phrase: p, actions: acts });
  const msg = r.message || r.error || "";
  if (msg) document.getElementById("replyBox").textContent = "„" + msg + "“";
  if (!r.ok) handleActionError(r);
  else showToast("✓ " + msg, { type: "ok", durationMs: 3500 });
  refresh();
}
function learnObject() { api({ op: "learn_object", label: document.getElementById("objLabel").value, category: document.getElementById("objCat").value }).then(() => { document.getElementById("objLabel").value = ""; refresh(); }); }
function addMemory() { api({ op: "add_memory", kind: document.getElementById("memKind").value, content: document.getElementById("memText").value }).then(() => { document.getElementById("memText").value = ""; refresh(); }); }
function showGame(r) {
  if (!r) return;
  if (!r.ok && r.ok !== undefined) handleActionError(r);
  document.getElementById("gameBox").textContent = r.message || r.utterance || r.error || "";
}
function connectDuck() { api({ op: "connect_duck", robot_name: document.getElementById("duckName").value, robot_ip: document.getElementById("duckIp").value }).then(refresh); }
async function doExport() {
  const r = await api({ op: "export_sync", passphrase: document.getElementById("syncPass").value });
  if (r.ok) {
    document.getElementById("syncData").value = r.bundle_b64;
    document.getElementById("syncOut").textContent = "Verschlüsselter Export erstellt.";
    showToast("✓ .mduck Export erstellt.", { type: "ok", durationMs: 3000 });
  } else {
    document.getElementById("syncOut").textContent = r.error || "Fehler";
    handleActionError(r);
  }
}
function formatImportSummary(r, preview) {
  if (!r || !r.ok) return "✕ Import fehlgeschlagen: " + ((r && (r.message_de || r.error)) || "Ungültiges Paket oder Passwort.");
  if (preview && r.preview) {
    const p = r.preview;
    const rt = p.routines || {};
    const ob = p.objects || {};
    return `✓ Vorschau (Schema v${p.schema_version || 1}): Tricks +${rt.add || 0} neu / ${rt.update || 0} aktualisiert / ${rt.tombstone || 0} gelöscht · Objekte: ${ob.compatible || 0} kompatibel, ${ob.needs_relearn || 0} neu einlernen · Einstellungen: ${p.preferences_count || 0}`;
  }
  if (r.applied) {
    const a = r.applied;
    const relearn = Array.isArray(a.objects_needs_relearn) && a.objects_needs_relearn.length
      ? ` · Neu einlernen: ${a.objects_needs_relearn.join(", ")}`
      : "";
    const rej = Array.isArray(a.rejected_preferences) && a.rejected_preferences.length
      ? ` · Sicherheitsfilter (nicht importiert): ${a.rejected_preferences.join(", ")}`
      : "";
    return `✓ Import abgeschlossen: ${a.routines || 0} Tricks, ${a.objects || 0} Objekte, ${a.preferences || 0} Einstellungen übernommen${relearn}${rej}.`;
  }
  return "✓ Import abgeschlossen.";
}
async function doImport(preview) {
  const r = await api({ op: "import_sync", passphrase: document.getElementById("syncPass").value, bundle_b64: document.getElementById("syncData").value, preview_only: preview });
  const text = formatImportSummary(r, preview);
  document.getElementById("syncOut").textContent = text;
  if (!r.ok) handleActionError(r);
  else showToast(text, { type: "ok", durationMs: 4500 });
  refresh();
}
async function fileToRamPayloads(file) {
  const bmp = await createImageBitmap(file);
  try {
    const scale = Math.min(1, 1024 / Math.max(bmp.width, bmp.height));
    const w = Math.max(64, Math.round(bmp.width * scale)), h = Math.max(64, Math.round(bmp.height * scale));
    const cvFull = document.createElement("canvas"); cvFull.width = w; cvFull.height = h;
    cvFull.getContext("2d").drawImage(bmp, 0, 0, w, h);
    const imageB64 = cvFull.toDataURL("image/jpeg", 0.88).split(",")[1];
    const side = Math.min(bmp.width, bmp.height) * 0.72, sx = Math.max(0, (bmp.width - side) / 2), sy = Math.max(0, (bmp.height - side) * 0.35);
    const cv = document.createElement("canvas"); cv.width = 32; cv.height = 32;
    const ctx = cv.getContext("2d"); ctx.drawImage(bmp, sx, sy, side, side, 0, 0, 32, 32);
    const rgba = ctx.getImageData(0, 0, 32, 32).data, rgb = new Uint8Array(32 * 32 * 3);
    for (let i = 0, j = 0; i < rgba.length; i += 4) { rgb[j++] = rgba[i]; rgb[j++] = rgba[i + 1]; rgb[j++] = rgba[i + 2]; }
    let bin = ""; for (let i = 0; i < rgb.length; i++) bin += String.fromCharCode(rgb[i]);
    return { imageB64, patchB64: btoa(bin) };
  } finally { bmp.close(); }
}
async function trainPersonPhotos() {
  const files = Array.from(document.getElementById("personPhotoFiles").files || []);
  const name = document.getElementById("personName").value, consent = document.getElementById("chkConsent").checked;
  if (!files.length) { document.getElementById("faceStatus").textContent = "Bitte zuerst 2–5 Fotos wählen."; return; }
  const patches = [], images = [];
  for (const f of files.slice(0, 12)) { const p = await fileToRamPayloads(f); patches.push(p.patchB64); images.push(p.imageB64); }
  const r = await api({ op: "train_person_photos", name, consent, patches_b64: patches, images_b64: images });
  document.getElementById("faceStatus").textContent = r.ok ? r.detail : r.error;
  document.getElementById("personPhotoFiles").value = ""; refresh();
}
async function testPersonPhoto() {
  const f = (document.getElementById("testPhotoFile").files || [])[0];
  if (!f) { document.getElementById("faceStatus").textContent = "Bitte ein Prüffoto wählen."; return; }
  const p = await fileToRamPayloads(f);
  const r = await api({ op: "recognize_person_photo", patch_b64: p.patchB64, image_b64: p.imageB64 });
  document.getElementById("faceStatus").textContent = r.detail || r.error;
  if (r.status === "recognized") document.getElementById("replyBox").textContent = `„Hallo ${(r.names && r.names.length > 1) ? r.names.join(" und ") : r.name}! Schön euch zu sehen!“`;
  document.getElementById("testPhotoFile").value = ""; refresh();
}

let LIVE_RUNNING = false, LIVE_CTX = null, LIVE_STREAM = null, LIVE_NEXT_TIME = 0, LIVE_SOURCES = [], LIVE_OUT_TEXT = "";
function flushLivePlayback() { for (const s of LIVE_SOURCES) { try { s.stop(); } catch {} } LIVE_SOURCES = []; if (LIVE_CTX) LIVE_NEXT_TIME = LIVE_CTX.currentTime; }
function playPcm24kB64(b64) {
  if (!LIVE_CTX) LIVE_CTX = new (window.AudioContext || window.webkitAudioContext)({ sampleRate: 24000 });
  const bin = atob(b64), n = bin.length >> 1; if (!n) return;
  const f32 = new Float32Array(n);
  for (let i = 0; i < n; i++) { let v = bin.charCodeAt(i * 2) | (bin.charCodeAt(i * 2 + 1) << 8); if (v >= 32768) v -= 65536; f32[i] = v / 32768; }
  const buf = LIVE_CTX.createBuffer(1, n, 24000); buf.copyToChannel(f32, 0);
  const src = LIVE_CTX.createBufferSource(); src.buffer = buf; src.connect(LIVE_CTX.destination);
  const startAt = Math.max(LIVE_CTX.currentTime + 0.02, LIVE_NEXT_TIME); src.start(startAt);
  LIVE_NEXT_TIME = startAt + buf.duration; LIVE_SOURCES.push(src);
  src.onended = () => { LIVE_SOURCES = LIVE_SOURCES.filter(x => x !== src); };
}
async function startLive(withMic) {
  const r = await api({ op: "live_start", provider: document.getElementById("liveProv").value });
  if (!r.ok) { document.getElementById("liveStatus").textContent = "Hinweis: " + (r.error || r.message_de || ""); handleActionError(r); return; }
  LIVE_RUNNING = true; LIVE_OUT_TEXT = "";
  LIVE_CTX = new (window.AudioContext || window.webkitAudioContext)({ sampleRate: 24000 }); LIVE_NEXT_TIME = LIVE_CTX.currentTime;
  document.getElementById("btnLiveStop").style.display = "inline-block";
  document.getElementById("liveTranscript").style.display = "block";
  document.getElementById("liveTranscript").textContent = "Live verbunden… sprich einfach los!";
  if (withMic && navigator.mediaDevices && navigator.mediaDevices.getUserMedia) {
    try {
      const targetRate = r.input_rate || 16000;
      LIVE_STREAM = await navigator.mediaDevices.getUserMedia({ audio: { echoCancellation: true, noiseSuppression: true, autoGainControl: true } });
      const capCtx = new (window.AudioContext || window.webkitAudioContext)();
      const src = capCtx.createMediaStreamSource(LIVE_STREAM), proc = capCtx.createScriptProcessor(4096, 1, 1);
      proc.onaudioprocess = ev => {
        if (!LIVE_RUNNING) return;
        const inp = ev.inputBuffer.getChannelData(0), ratio = capCtx.sampleRate / targetRate, outLen = Math.floor(inp.length / ratio);
        const pcm = new Uint8Array(outLen * 2);
        for (let i = 0; i < outLen; i++) { const s = Math.max(-1, Math.min(1, inp[Math.floor(i * ratio)])); const v = s < 0 ? s * 32768 : s * 32767; pcm[i * 2] = v & 0xFF; pcm[i * 2 + 1] = (v >> 8) & 0xFF; }
        let bin = ""; for (let i = 0; i < pcm.length; i++) bin += String.fromCharCode(pcm[i]);
        api({ op: "live_audio", pcm_b64: btoa(bin) });
      };
      src.connect(proc); proc.connect(capCtx.destination);
      LIVE_STREAM._capCtx = capCtx; LIVE_STREAM._proc = proc;
    } catch {}
  }
  refresh(); pollLiveLoop();
}
async function pollLiveLoop() {
  try {
    while (LIVE_RUNNING) {
      const r = await api({ op: "live_poll" });
      if (!r || r.network_error || r.ok === false) {
        if (r && !r.network_error) handleActionError(r, "Live-Verbindung unterbrochen.");
        LIVE_RUNNING = false;
        break;
      }
      for (const ev of (r.events || [])) {
        if (ev.interrupted) { flushLivePlayback(); LIVE_OUT_TEXT = ""; }
        if (ev.audio_pcm24k_b64) playPcm24kB64(ev.audio_pcm24k_b64);
        if (ev.model_transcript) { LIVE_OUT_TEXT = (LIVE_OUT_TEXT + ev.model_transcript).slice(-420); document.getElementById("liveTranscript").textContent = "Ente: " + LIVE_OUT_TEXT; document.getElementById("replyBox").textContent = "„" + LIVE_OUT_TEXT + "“"; }
        if (ev.user_transcript) document.getElementById("liveStatus").textContent = "Du (Live): " + ev.user_transcript;
        if (ev.error) { document.getElementById("liveStatus").textContent = "Fehler: " + ev.error; showToast("⚠ " + ev.error, { type: "err" }); }
      }
      if (!r.active) { LIVE_RUNNING = false; break; }
    }
  } catch (err) {
    showToast("⚠ Live-Audio Fehler: " + ((err && err.message) || err), { type: "err" });
  } finally {
    LIVE_RUNNING = false;
    flushLivePlayback();
    if (LIVE_STREAM) {
      try { LIVE_STREAM.getTracks().forEach(tr => tr.stop()); if (LIVE_STREAM._capCtx) LIVE_STREAM._capCtx.close(); } catch {}
      LIVE_STREAM = null;
    }
    const stopBtn = document.getElementById("btnLiveStop");
    if (stopBtn) stopBtn.style.display = "none";
    refresh();
  }
}
function stopLive() {
  if (!LIVE_RUNNING) return;
  LIVE_RUNNING = false; flushLivePlayback();
  if (LIVE_STREAM) { LIVE_STREAM.getTracks().forEach(tr => tr.stop()); if (LIVE_STREAM._capCtx) LIVE_STREAM._capCtx.close(); LIVE_STREAM = null; }
  api({ op: "live_stop" }).then(refresh);
}

applyColorScheme(COLOR_SCHEME);
applyTheme(CURRENT_THEME);
(async function bootApp() {
  await refreshAllV3();
  if (!I18N_LOADED_LANG) {
    await loadI18n(detectInitialLanguage(LAST_STATUS && LAST_STATUS.app_language));
  }
})();
