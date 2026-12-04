"use strict";

(() => {
  const DEFAULT_TAGS = ["Музыка", "Подкасты", "Lo-Fi", "Игры", "Новинки"];
  const el = (id) => document.getElementById(id);

  let state = null;
  let lastVersion = 0;
  let lastToastId = 0;
  let activeSection = "download"; // "download" | "discover"
  let discoverMode = "youtube"; // "youtube" | "music" | "authors" | "subscriptions"
  let channelTab = "latest"; // "latest" | "popular"
  let historyOpen = false;
  let previewDebounce = null;
  let pollingTimer = null;

  // Format Prompt selection
  let selVideo = new Set(["720p"]);
  let selMusic = new Set();
  let selAudio = "__use_settings__";
  let selPlaylist = new Set();
  let promptSubs = false;
  let promptSponsorblock = false;
  let currentPromptId = 0;
  let currentPlaylistKey = "";
  let currentAudioKey = "";

  // Player state
  let loadedStreamUrl = "";
  let waitingPairedReady = false;
  let lastDashSyncAt = 0;
  let playerBrightness = 1.0;
  let playerVolume = 1.0;
  let hudTimer = null;
  let seekingDragging = false;
  let playerDragState = null;

  const TINY_SILENT_WAV =
    "data:audio/wav;base64,UklGRigAAABXQVZFZm10IBIAAAABAAEARKwAAIhYAQACABAAAABkYXRhAgAAAAEA";

  function unlockAudioOnGesture() {
    const aud = el("player-audio");
    if (!aud || aud.dataset.unlocked === "1") return;
    aud.dataset.unlocked = "1";
    const prevSrc = aud.getAttribute("src");
    if (!prevSrc) {
      aud.src = TINY_SILENT_WAV;
      aud.volume = 0;
      aud.play()
        .then(() => {
          aud.pause();
          aud.volume = playerVolume;
        })
        .catch(() => {});
    }
  }

  const FALLBACK_AVATAR =
    "data:image/svg+xml;utf8," +
    encodeURIComponent(
      '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64"><rect width="64" height="64" rx="32" fill="#18181b"/><circle cx="32" cy="24" r="10" fill="#a1a1aa"/><path d="M16 52c0-9 7-14 16-14s16 5 16 14" fill="#a1a1aa"/></svg>'
    );

  function esc(str) {
    return String(str ?? "")
      .replaceAll("&", "&amp;")
      .replaceAll("<", "&lt;")
      .replaceAll(">", "&gt;")
      .replaceAll('"', "&quot;")
      .replaceAll("'", "&#39;");
  }

  function hasApi() {
    return Boolean(window.pywebview && window.pywebview.api);
  }

  async function apiCall(method, ...args) {
    if (!hasApi() || typeof window.pywebview.api[method] !== "function") {
      return null;
    }
    return window.pywebview.api[method](...args);
  }

  function showToast(message, severity = "info") {
    if (!message) return;
    const container = el("toast-container");
    const node = document.createElement("div");
    node.className = `toast ${severity}`;
    node.textContent = message;
    container.appendChild(node);
    setTimeout(() => {
      node.classList.add("hiding");
      setTimeout(() => node.remove(), 240);
    }, 3400);
  }

  function applyThemePalette(themeId, palettes) {
    const pal = (palettes && palettes[themeId]) || (palettes && palettes["nothing-os"]);
    if (!pal) return;
    const root = document.documentElement;
    root.style.setProperty("--bg", pal.bg);
    root.style.setProperty("--surface", pal.surface);
    root.style.setProperty("--panel", pal.panel);
    root.style.setProperty("--text", pal.text);
    root.style.setProperty("--muted", pal.muted);
    root.style.setProperty("--primary", pal.primary);
    root.style.setProperty("--primary-glow", pal.primary_glow);
    root.style.setProperty("--accent", pal.accent);
    root.style.setProperty("--border", pal.border);
    root.style.setProperty("--success", pal.success);
    root.style.setProperty("--warning", pal.warning);
    root.style.setProperty("--error", pal.error);
    root.style.setProperty("--btn-fg", pal.btn_fg);
  }

  function switchSection(section) {
    activeSection = section === "discover" ? "discover" : "download";
    el("nav-tab-download").classList.toggle("active", activeSection === "download");
    el("nav-tab-discover").classList.toggle("active", activeSection === "discover");
    el("view-download").classList.toggle("active", activeSection === "download");
    el("view-discover").classList.toggle("active", activeSection === "discover");
  }

  function switchDiscoverMode(mode) {
    discoverMode = mode;
    document.querySelectorAll(".mode-chip").forEach((btn) => {
      btn.classList.toggle("active", btn.dataset.mode === discoverMode);
    });
    el("btn-check-subs-top").classList.toggle("hidden", discoverMode !== "subscriptions");
    renderDiscover();
  }

  function formatPlayerTime(sec) {
    if (!Number.isFinite(sec) || sec < 0) return "0:00";
    const total = Math.floor(sec);
    const h = Math.floor(total / 3600);
    const m = Math.floor((total % 3600) / 60);
    const s = total % 60;
    const pad = (n) => String(n).padStart(2, "0");
    return h > 0 ? `${h}:${pad(m)}:${pad(s)}` : `${m}:${pad(s)}`;
  }

  // ── Rendering: Header, Download View, Logs ──────────────────────────────

  function renderMain(s) {
    applyThemePalette(s.theme_id, s.palettes);

    const cfg = s.config || {};
    if (cfg.app_version) {
      el("app-version-pill").textContent = `v${cfg.app_version}`;
      el("ota-current-ver").textContent = `Текущая версия: v${cfg.app_version}`;
    }

    el("video-info-line").textContent = `Озвучка: ${cfg.video_audio_label || "Авто (лучшее)"}`;
    el("video-dir-line").textContent = cfg.effective_video_dir || "";
    el("music-info-line").textContent = `Озвучка: ${cfg.music_audio_label || "Авто (оригинал)"}`;
    el("music-dir-line").textContent = cfg.effective_music_dir || "";

    const deps = s.deps || {};
    el("pill-proxy").textContent = deps.proxy_badge || "Прокси: нет";
    el("pill-cookies").textContent = deps.cookies_badge || "Cookies: нет";
    el("pill-js").textContent = deps.js_runtime ? `JS: ${deps.js_runtime}` : "JS: нет";

    const depBanner = el("dep-banner");
    if (deps.missing && deps.missing.length) {
      depBanner.textContent = `Внимание: не найдены зависимости: ${deps.missing.join(", ")}. Установите yt-dlp и ffmpeg.`;
      depBanner.classList.remove("hidden");
    } else {
      depBanner.classList.add("hidden");
    }

    const pv = s.preview || {};
    el("preview-strip").setAttribute("data-state", pv.state || "idle");
    el("preview-text").textContent = pv.text || "Вставьте ссылку — проверим доступные форматы и дорожки";

    const pg = s.progress || {};
    el("progress-status").textContent = pg.status_text || "● Готов к загрузке";
    const pct = pg.percent;
    el("progress-pct").textContent = pct == null ? "..." : `${Math.round(pct)}%`;
    const fill = el("progress-fill");
    const card = el("progress-card");
    if (pg.is_downloading) {
      card.classList.add("active");
      el("btn-cancel").classList.remove("hidden");
      if (pct == null) {
        fill.classList.add("indeterminate");
      } else {
        fill.classList.remove("indeterminate");
        fill.style.width = `${Math.max(0, Math.min(100, pct))}%`;
      }
    } else {
      card.classList.remove("active");
      el("btn-cancel").classList.add("hidden");
      fill.classList.remove("indeterminate");
      fill.style.width = `${Math.max(0, Math.min(100, pct || 0))}%`;
    }

    renderQueue(s.queue || []);
    renderLogs(s.logs || []);
  }

  function renderQueue(items) {
    el("queue-title").textContent = `Очередь (${items.length})`;
    const list = el("queue-list");
    if (!items.length) {
      list.innerHTML = `<div class="empty-state">Очередь пуста.<br />Вставьте ссылку или найдите ролик во вкладке «Поиск и Подписки».</div>`;
      return;
    }

    list.innerHTML = items
      .map((it) => {
        const icon = it.is_audio ? "🎵" : "🎬";
        const pct = it.percent != null ? `${Math.round(it.percent)}%` : "";
        const subDir = it.subdir ? ` → ${esc(it.subdir)}` : "";
        let statusCls = it.status;
        let statusLabel = it.stage_label || it.status;
        if (it.status === "done") statusLabel = it.filename || "готово";
        if (it.status === "error") statusLabel = it.error || "ошибка";

        return `
          <div class="queue-item" data-id="${it.item_id}">
            <div class="queue-item-top">
              <div class="queue-item-left">
                <span class="q-badge">${icon} ${esc(it.quality_label)}${subDir}</span>
                <span class="q-title" title="${esc(it.title)}">${esc(it.title)}</span>
              </div>
              <div class="q-actions">
                <button class="q-icon-btn" data-act="folder" data-id="${it.item_id}" title="Открыть папку">📂</button>
                <button class="q-icon-btn" data-act="remove" data-id="${it.item_id}" title="Удалить">✕</button>
              </div>
            </div>
            <div class="queue-item-meta">
              <span class="q-status ${esc(statusCls)}">${esc(statusLabel)}</span>
              <span>${esc(pct)}</span>
            </div>
            <div class="q-mini-bar">
              <div class="q-mini-bar-fill" style="width: ${it.percent != null ? Math.max(0, Math.min(100, it.percent)) : 0}%;"></div>
            </div>
          </div>
        `;
      })
      .join("");
  }

  function renderLogs(logs) {
    const view = el("log-view");
    const wasAtBottom = view.scrollHeight - view.scrollTop - view.clientHeight < 36;
    view.innerHTML = logs
      .map(
        (l) => `
        <div class="log-line ${esc(l.level)}">
          <span class="log-time">${esc(l.time)}</span>
          <span class="log-msg">${esc(l.text)}</span>
        </div>
      `
      )
      .join("");
    if (wasAtBottom) {
      view.scrollTop = view.scrollHeight;
    }
  }

  // ── Rendering: Search, Quick Tags, Authors, Channel Profile & Subscriptions

  function renderQuickTags(s) {
    const presets = (s.config && s.config.custom_search_presets) || DEFAULT_TAGS;
    const strip = el("quick-tags-strip");
    strip.innerHTML =
      presets
        .map(
          (tag) =>
            `<button class="quick-tag" type="button" data-qtag="${esc(tag)}"># ${esc(tag)}</button>`
        )
        .join("") +
      `<button id="btn-open-tags-modal" class="quick-tag quick-tag-edit" type="button">⚙ Настроить теги</button>`;

    const editList = el("tags-editor-list");
    editList.innerHTML = presets.length
      ? presets
          .map(
            (tag) => `
          <span class="history-chip">
            <span>${esc(tag)}</span>
            <button class="history-chip-del" type="button" data-del-tag="${esc(tag)}">✕</button>
          </span>
        `
          )
          .join("")
      : `<span class="muted-note">Тегов пока нет — добавьте свой запрос выше.</span>`;
  }

  function renderSearchHistory(s) {
    const box = el("search-history-box");
    const history = (s.config && s.config.recent_searches) || [];
    if (!historyOpen || !history.length) {
      box.classList.add("hidden");
      box.innerHTML = "";
      return;
    }
    box.classList.remove("hidden");
    box.innerHTML = `
      <div class="history-head">
        <span>История поиска</span>
        <button id="btn-clear-history" class="btn btn-ghost btn-mini" type="button">Очистить всё</button>
      </div>
      <div class="history-chips">
        ${history
          .map(
            (q) => `
          <span class="history-chip">
            <button class="history-chip-text" type="button" data-hist-q="${esc(q)}">${esc(q)}</button>
            <button class="history-chip-del" type="button" data-hist-del="${esc(q)}" title="Удалить">✕</button>
          </span>
        `
          )
          .join("")}
      </div>
    `;
  }

  function isChannelSubscribed(cid) {
    const list = (state && state.config && state.config.subscribed_channels) || [];
    return list.some((c) => c.channel_id === cid);
  }

  function getChannelSubEntry(cid) {
    const list = (state && state.config && state.config.subscribed_channels) || [];
    return list.find((c) => c.channel_id === cid) || null;
  }

  function renderAuthorCard(ch, compact = false) {
    const subLine = [ch.handle, ch.subscriber_count_text].filter(Boolean).join(" · ");
    const subbed = isChannelSubscribed(ch.channel_id);
    return `
      <div class="author-card" data-open-channel="${esc(ch.channel_id)}">
        <img class="author-avatar" referrerpolicy="no-referrer" src="${esc(ch.avatar_url || FALLBACK_AVATAR)}" alt="${esc(ch.title)}" onerror="this.src='${FALLBACK_AVATAR}'" />
        <div class="author-info">
          <div class="author-title">${esc(ch.title)}${ch.is_verified ? " ✓" : ""}</div>
          <div class="author-sub">${esc(subLine || "Канал YouTube")}</div>
          ${!compact && ch.description ? `<div class="author-desc">${esc(ch.description)}</div>` : ""}
        </div>
        <button class="btn ${subbed ? "btn-secondary" : "btn-accent-outline"} btn-mini" type="button" data-sub-channel="${esc(ch.channel_id)}">
          ${subbed ? "✓ Подписан" : "+ Подписаться"}
        </button>
      </div>
    `;
  }

  function renderMediaCard(v, idx) {
    const metaParts = [v.artist, v.view_count_text, v.published_ago].filter(Boolean);
    const metaText = metaParts.join(" · ");
    const isLive = v.published_ago === "В эфире";
    const durBadge = isLive ? "LIVE" : v.duration_label || "";
    const thumbCls = v.is_music ? "media-thumb-wrap square" : "media-thumb-wrap";
    return `
      <article class="media-card" data-play-idx="${idx}" data-url="${esc(v.url)}">
        <div class="${thumbCls}" data-play-item="1">
          <img class="media-thumb" referrerpolicy="no-referrer" src="${esc(v.thumbnail_url || FALLBACK_AVATAR)}" alt="${esc(v.title)}" onerror="this.src='${FALLBACK_AVATAR}'" />
          ${durBadge ? `<span class="media-dur ${isLive ? "live" : ""}">${esc(durBadge)}</span>` : ""}
        </div>
        <div class="media-info">
          <div class="media-title" title="${esc(v.title)}">${esc(v.title)}</div>
          <div class="media-meta" title="${esc(metaText)}">${esc(metaText || "YouTube")}</div>
          <div class="media-actions">
            <button class="btn btn-accent-outline btn-mini" type="button" data-play-item="1">
              ${v.is_music ? "▶ Слушать" : "▶ Смотреть"}
            </button>
            <button class="btn btn-primary btn-mini" type="button" data-dl-url="${esc(v.url)}">
              ⬇ Скачать
            </button>
          </div>
        </div>
      </article>
    `;
  }

  let visibleMediaPool = [];
  let visibleChannelPool = [];

  function findChannelById(cid) {
    return (
      visibleChannelPool.find((c) => c.channel_id === cid) ||
      getChannelSubEntry(cid) ||
      (state && state.channel && state.channel.profile && state.channel.profile.channel_id === cid
        ? state.channel.profile
        : null)
    );
  }

  function renderChannelProfileView(s) {
    const container = el("channel-profile-view");
    const chState = s.channel || {};
    if (!chState.open || !chState.profile) {
      container.classList.add("hidden");
      container.innerHTML = "";
      return false;
    }

    container.classList.remove("hidden");
    const p = chState.profile;
    visibleChannelPool = [p];
    const subbed = isChannelSubscribed(p.channel_id);
    const subEntry = getChannelSubEntry(p.channel_id);
    const autoDl = Boolean(subEntry && subEntry.auto_download);
    const videos = channelTab === "popular" ? chState.popular_videos || [] : p.latest_videos || [];
    visibleMediaPool = videos;

    const statsLine = [p.handle, p.subscriber_count_text, p.video_count_text]
      .filter(Boolean)
      .join(" · ");

    let bodyHtml = "";
    if (chState.loading) {
      bodyHtml = `<div class="empty-state">Загрузка видео канала...</div>`;
    } else if (chState.error) {
      bodyHtml = `<div class="modal-error">${esc(chState.error)}</div>`;
    } else if (channelTab === "popular" && chState.popular_loading) {
      bodyHtml = `<div class="empty-state">Загрузка популярных видео...</div>`;
    } else if (channelTab === "popular" && chState.popular_error) {
      bodyHtml = `<div class="modal-error">${esc(chState.popular_error)}</div>`;
    } else if (!videos.length) {
      bodyHtml = `<div class="empty-state">Видео не найдены.</div>`;
    } else {
      bodyHtml = `<div class="results-grid">${videos.map((v, i) => renderMediaCard(v, i)).join("")}</div>`;
    }

    container.innerHTML = `
      <div class="channel-banner-box">
        ${p.banner_url ? `<img class="channel-banner-img" referrerpolicy="no-referrer" src="${esc(p.banner_url)}" alt="${esc(p.title)}" />` : ""}
        <div class="channel-header-body">
          <img class="channel-avatar-lg" referrerpolicy="no-referrer" src="${esc(p.avatar_url || FALLBACK_AVATAR)}" alt="${esc(p.title)}" onerror="this.src='${FALLBACK_AVATAR}'" />
          <div class="channel-header-meta">
            <div class="channel-title-lg">${esc(p.title)}${p.is_verified ? " ✓" : ""}</div>
            <div class="channel-stats-line">${esc(statsLine)}</div>
            ${p.description ? `<div class="channel-desc-text">${esc(p.description)}</div>` : ""}
          </div>
          <div class="channel-header-actions">
            <button id="btn-channel-back" class="btn btn-secondary btn-mini" type="button">← Назад</button>
            <button class="btn ${subbed ? "btn-secondary" : "btn-primary"} btn-mini" type="button" data-sub-channel="${esc(p.channel_id)}">
              ${subbed ? "✓ Подписан" : "+ Подписаться"}
            </button>
            ${
              subbed
                ? `<button id="btn-channel-autodl" class="subs-pill-toggle ${autoDl ? "on" : ""}" type="button">${
                    autoDl ? "Автозагрузка 1080p: ВКЛ" : "Автозагрузка 1080p: ВЫКЛ"
                  }</button>`
                : ""
            }
          </div>
        </div>
      </div>

      <div class="channel-tabs">
        <button id="ch-tab-latest" class="mode-chip ${channelTab === "latest" ? "active" : ""}" type="button">Новое</button>
        <button id="ch-tab-popular" class="mode-chip ${channelTab === "popular" ? "active" : ""}" type="button">Популярное</button>
      </div>
      ${bodyHtml}
    `;
    return true;
  }

  function renderSubscriptionsView(s) {
    const view = el("subscriptions-view");
    const subsList = (s.config && s.config.subscribed_channels) || [];
    const subState = s.subscriptions || {};
    const feed = subState.feed || [];
    visibleChannelPool = subsList;
    visibleMediaPool = feed;

    if (!subsList.length) {
      view.innerHTML = `<div class="empty-state">Вы пока не подписаны ни на одного автора.<br />Перейдите во вкладку «Авторы» или найдите канал в поиске YouTube и нажмите «Подписаться».</div>`;
      return;
    }

    const pills = subsList
      .map(
        (c) => `
      <div class="subs-pill">
        <img class="subs-pill-avatar" referrerpolicy="no-referrer" src="${esc(c.avatar_url || FALLBACK_AVATAR)}" alt="${esc(c.title)}" onerror="this.src='${FALLBACK_AVATAR}'" />
        <button class="subs-pill-name" type="button" data-open-channel="${esc(c.channel_id)}">${esc(c.title)}</button>
        <button class="subs-pill-toggle ${c.auto_download ? "on" : ""}" type="button" data-autodl-id="${esc(c.channel_id)}" title="Автоскачивание 1080p">
          ${c.auto_download ? "1080p ВКЛ" : "Авто"}
        </button>
        <button class="history-chip-del" type="button" data-sub-channel="${esc(c.channel_id)}" title="Отписаться">✕</button>
      </div>
    `
      )
      .join("");

    let feedHtml = "";
    if (subState.checking) {
      feedHtml = `<div class="empty-state">Проверяем свежие видео на ваших каналах...</div>`;
    } else if (!feed.length) {
      feedHtml = `<div class="empty-state">Нажмите «⟳ Проверить новинки», чтобы загрузить ленту подписок.</div>`;
    } else {
      feedHtml = `<div class="results-grid">${feed.map((v, i) => renderMediaCard(v, i)).join("")}</div>`;
    }

    view.innerHTML = `
      <div class="subs-channels-bar">${pills}</div>
      ${
        subState.last_check_summary
          ? `<div class="hint-line">${esc(subState.last_check_summary)}${subState.last_check_at ? ` · ${esc(subState.last_check_at)}` : ""}</div>`
          : ""
      }
      ${feedHtml}
    `;
  }

  function renderDiscover() {
    if (!state) return;
    const s = state;
    renderQuickTags(s);
    renderSearchHistory(s);

    const subsCount = ((s.config && s.config.subscribed_channels) || []).length;
    const badge = el("subs-count-badge");
    badge.textContent = String(subsCount);
    badge.classList.toggle("hidden", subsCount === 0);

    const channelShowing = renderChannelProfileView(s);
    const subsView = el("subscriptions-view");
    const searchView = el("search-results-view");

    if (channelShowing) {
      subsView.classList.add("hidden");
      searchView.classList.add("hidden");
      return;
    }

    if (discoverMode === "subscriptions") {
      subsView.classList.remove("hidden");
      searchView.classList.add("hidden");
      renderSubscriptionsView(s);
      return;
    }

    subsView.classList.add("hidden");
    searchView.classList.remove("hidden");

    const sr = s.search || {};
    const videos = sr.videos || [];
    const channels = sr.channels || [];
    visibleChannelPool = channels;
    visibleMediaPool = videos;

    if (sr.loading) {
      searchView.innerHTML = `<div class="empty-state">Ищем «${esc(sr.query)}»...</div>`;
      return;
    }
    if (sr.error) {
      searchView.innerHTML = `<div class="modal-error">${esc(sr.error)}</div>`;
      return;
    }
    if (!videos.length && !channels.length) {
      if (sr.query) {
        searchView.innerHTML = `<div class="empty-state">По запросу «${esc(sr.query)}» ничего не найдено.</div>`;
      } else {
        searchView.innerHTML = `<div class="empty-state">Введите запрос выше или выберите тег для быстрого поиска.<br />Доступны видео, музыка, профили авторов с вкладками «Новое» / «Популярное» и онлайн-просмотр до 1080p 60fps.</div>`;
      }
      return;
    }

    let html = "";
    if (channels.length) {
      html += `<div class="group-title">Авторы</div>`;
      html += `<div class="authors-strip">${channels.map((c) => renderAuthorCard(c, sr.mode !== "authors")).join("")}</div>`;
    }
    if (videos.length) {
      html += `<div class="group-title" style="margin-top: 4px;">${sr.mode === "music" ? "Треки" : "Видео"}</div>`;
      html += `<div class="results-grid">${videos.map((v, i) => renderMediaCard(v, i)).join("")}</div>`;
    }
    searchView.innerHTML = html;
  }

  // ── Format Picker Modal ─────────────────────────────────────────────────

  function renderPrompt(s) {
    const backdrop = el("prompt-backdrop");
    const prompt = s.prompt;
    if (!prompt) {
      backdrop.classList.add("hidden");
      backdrop.setAttribute("aria-hidden", "true");
      currentPromptId = 0;
      return;
    }

    backdrop.classList.remove("hidden");
    backdrop.setAttribute("aria-hidden", "false");

    if (prompt.id !== currentPromptId) {
      currentPromptId = prompt.id;
      currentPlaylistKey = "";
      currentAudioKey = "";
      selVideo = new Set(["720p"]);
      selMusic = new Set();
      selAudio = "__use_settings__";
      selPlaylist = new Set();
      promptSubs = Boolean(prompt.download_subtitles);
      promptSponsorblock = Boolean(prompt.sponsorblock_enabled);
      el("prompt-subtitles").checked = promptSubs;
      el("prompt-sponsorblock").checked = promptSponsorblock;
      el("prompt-error").classList.add("hidden");
    }

    el("prompt-summary").textContent = prompt.summary || "";
    const statusEl = el("prompt-probe-status");
    statusEl.textContent = prompt.probe_status || "";
    statusEl.classList.toggle("error", Boolean(prompt.probe_error));

    el("btn-prompt-play").classList.toggle("hidden", !prompt.target_url);

    const meta = prompt.meta || null;
    const probed = Boolean(meta && meta.formats_probed);
    const vAvail = meta && Array.isArray(meta.available_video_qualities)
      ? new Set(meta.available_video_qualities)
      : null;
    const mAvail = meta && Array.isArray(meta.available_music_qualities)
      ? new Set(meta.available_music_qualities)
      : null;
    const vNotes = (meta && meta.video_notes) || {};
    const mNotes = (meta && meta.music_notes) || {};

    el("prompt-video-chips").innerHTML = (s.video_presets || [])
      .map((p) => {
        const selected = selVideo.has(p.id) ? "selected" : "";
        const supported = !probed || !vAvail || vAvail.has(p.id);
        const note = vNotes[p.id] || (probed && !supported ? "нет" : "");
        return `<button type="button" class="format-chip ${selected}" data-kind="video" data-val="${esc(p.id)}" ${!supported ? 'style="opacity:0.48;"' : ""}>
          ${esc(p.label)}${note ? `<span class="chip-note">· ${esc(note)}</span>` : ""}
        </button>`;
      })
      .join("");

    el("prompt-music-chips").innerHTML = (s.music_presets || [])
      .map((p) => {
        const selected = selMusic.has(p.id) ? "selected" : "";
        const supported = !probed || !mAvail || mAvail.has(p.id);
        const note = mNotes[p.id] || (probed && !supported ? "нет" : "");
        return `<button type="button" class="format-chip ${selected}" data-kind="music" data-val="${esc(p.id)}" ${!supported ? 'style="opacity:0.48;"' : ""}>
          ${esc(p.label)}${note ? `<span class="chip-note">· ${esc(note)}</span>` : ""}
        </button>`;
      })
      .join("");

    const tracks = meta && Array.isArray(meta.audio_tracks) ? meta.audio_tracks : [];
    const audioOpts = [
      { code: "__use_settings__", label: "Как в настройках" },
      ...(tracks.length ? tracks : s.audio_options || []),
    ];
    const audioKey = JSON.stringify(audioOpts);
    if (audioKey !== currentAudioKey) {
      currentAudioKey = audioKey;
      el("prompt-audio-chips").innerHTML = audioOpts
        .map((a) => {
          const sel = selAudio === a.code ? "selected" : "";
          return `<button type="button" class="format-chip ${sel}" data-kind="audio" data-val="${esc(a.code)}">${esc(a.label)}</button>`;
        })
        .join("");
    }

    const plSection = el("prompt-playlist-section");
    if (prompt.is_playlist) {
      plSection.classList.remove("hidden");
      const pl = prompt.playlist || {};
      const btnLoad = el("btn-load-playlist");
      const btnAll = el("btn-pl-all");
      const btnNone = el("btn-pl-none");
      const plList = el("playlist-list");
      const plStatus = el("playlist-status");

      if (pl.state === "idle") {
        btnLoad.disabled = false;
        btnLoad.textContent = "≡ Выбрать треки из плейлиста";
        btnAll.classList.add("hidden");
        btnNone.classList.add("hidden");
        plList.classList.add("hidden");
        plStatus.textContent = "";
      } else if (pl.state === "loading") {
        btnLoad.disabled = true;
        btnLoad.textContent = "⟳ Загружаем список...";
        plStatus.textContent = "Читаем элементы плейлиста...";
      } else if (pl.state === "error") {
        btnLoad.disabled = false;
        btnLoad.textContent = "↻ Повторить";
        plStatus.textContent = pl.error || "Ошибка плейлиста";
      } else if (pl.state === "loaded") {
        btnLoad.classList.add("hidden");
        btnAll.classList.remove("hidden");
        btnNone.classList.remove("hidden");
        plList.classList.remove("hidden");
        const entries = pl.entries || [];
        const pKey = `${prompt.id}:${entries.length}`;
        if (pKey !== currentPlaylistKey) {
          currentPlaylistKey = pKey;
          selPlaylist = new Set(entries.map((e) => e.url));
          plList.innerHTML = entries
            .map(
              (e) => `
            <label class="pl-row">
              <input type="checkbox" data-pl-url="${esc(e.url)}" ${selPlaylist.has(e.url) ? "checked" : ""} />
              <span>${esc(e.label)}</span>
            </label>
          `
            )
            .join("");
        }
        plStatus.textContent = `${pl.title ? pl.title + " — " : ""}выбрано ${selPlaylist.size} из ${entries.length}`;
      }
    } else {
      plSection.classList.add("hidden");
    }
  }

  // ── Built-in 1080p 60fps Synced DASH Online Player ──────────────────────

  function showPlayerHud(text) {
    const hud = el("player-hud");
    hud.textContent = text;
    hud.classList.remove("hidden");
    clearTimeout(hudTimer);
    hudTimer = setTimeout(() => hud.classList.add("hidden"), 900);
  }

  function teardownPlayerElements() {
    const vid = el("player-video");
    const aud = el("player-audio");
    vid.pause();
    aud.pause();
    vid.removeAttribute("src");
    aud.removeAttribute("src");
    vid.load();
    aud.load();
    loadedStreamUrl = "";
    waitingPairedReady = false;
    lastDashSyncAt = 0;
  }

  function tryStartPairedPlayback() {
    if (!waitingPairedReady || !hasPairedDashAudio()) return;
    const vid = el("player-video");
    const aud = el("player-audio");
    if (vid.readyState >= 2 && aud.readyState >= 2) {
      waitingPairedReady = false;
      el("player-loading").classList.add("hidden");
      vid.currentTime = 0;
      aud.currentTime = 0;
      lastDashSyncAt = Date.now();
      aud.volume = playerVolume;
      vid.play().catch(() => {});
      aud.play().catch(() => {});
    }
  }

  function renderPlayer(s) {
    const backdrop = el("player-backdrop");
    const pl = s.player || {};
    if (!pl.open) {
      backdrop.classList.add("hidden");
      backdrop.setAttribute("aria-hidden", "true");
      if (loadedStreamUrl) teardownPlayerElements();
      return;
    }

    backdrop.classList.remove("hidden");
    backdrop.setAttribute("aria-hidden", "false");

    el("player-title").textContent = pl.title || "Онлайн-проигрыватель";
    const resBadge = pl.height
      ? `${pl.height}p${pl.fps && pl.fps >= 48 ? " " + Math.round(pl.fps) + "fps" : ""}`
      : pl.is_audio
        ? "Аудио"
        : "";
    el("player-sub").textContent = [pl.artist, resBadge].filter(Boolean).join(" · ");

    const loadingEl = el("player-loading");
    loadingEl.classList.toggle("hidden", !pl.loading);
    const errBox = el("player-error");
    if (pl.error) {
      errBox.textContent = pl.error;
      errBox.classList.remove("hidden");
    } else {
      errBox.classList.add("hidden");
    }

    const vid = el("player-video");
    const aud = el("player-audio");
    const coverBox = el("player-music-cover");

    if (!pl.loading && !pl.error && pl.stream_url && pl.stream_url !== loadedStreamUrl) {
      loadedStreamUrl = pl.stream_url;
      waitingPairedReady = false;
      el("player-seek").value = "0";
      el("player-time-cur").textContent = "0:00";
      el("player-time-dur").textContent = formatPlayerTime(pl.duration_seconds || 0);
      el("player-speed").value = "1";

      if (pl.is_audio) {
        vid.classList.add("hidden");
        coverBox.classList.remove("hidden");
        el("player-music-img").src = pl.thumbnail_url || FALLBACK_AVATAR;
        aud.src = pl.stream_url;
        aud.volume = playerVolume;
        aud.playbackRate = 1.0;
        aud.play().catch(() => {});
      } else {
        coverBox.classList.add("hidden");
        vid.classList.remove("hidden");
        vid.style.filter = `brightness(${playerBrightness.toFixed(2)})`;
        vid.playbackRate = 1.0;
        if (pl.audio_stream_url) {
          vid.muted = true;
          aud.src = pl.audio_stream_url;
          aud.volume = playerVolume;
          aud.playbackRate = 1.0;
          vid.src = pl.stream_url;
          lastDashSyncAt = Date.now();
          aud.play().catch(() => {});
          vid.play().catch(() => {});
        } else {
          vid.muted = false;
          vid.volume = playerVolume;
          vid.src = pl.stream_url;
          aud.removeAttribute("src");
          aud.load();
          vid.play().catch(() => {});
        }
      }
    }
  }

  function activePrimaryMedia() {
    const pl = state && state.player;
    return pl && pl.is_audio ? el("player-audio") : el("player-video");
  }

  function hasPairedDashAudio() {
    const pl = state && state.player;
    return Boolean(pl && !pl.is_audio && pl.audio_stream_url);
  }

  function togglePlayerPlayPause() {
    const primary = activePrimaryMedia();
    const aud = el("player-audio");
    if (primary.paused) {
      primary.play().catch(() => {});
      if (hasPairedDashAudio()) {
        aud.currentTime = primary.currentTime;
        aud.play().catch(() => {});
      }
      showPlayerHud("▶ Воспроизведение");
    } else {
      primary.pause();
      if (hasPairedDashAudio()) aud.pause();
      showPlayerHud("⏸ Пауза");
    }
  }

  function seekPlayerBy(deltaSec) {
    const primary = activePrimaryMedia();
    const aud = el("player-audio");
    const dur = Number.isFinite(primary.duration) ? primary.duration : 1e9;
    const next = Math.max(0, Math.min(dur, (primary.currentTime || 0) + deltaSec));
    primary.currentTime = next;
    if (hasPairedDashAudio()) aud.currentTime = next;
    showPlayerHud(deltaSec < 0 ? `⏪ ${deltaSec} сек` : `⏩ +${deltaSec} сек`);
  }

  function bindPlayerEngine() {
    const vid = el("player-video");
    const aud = el("player-audio");
    const seek = el("player-seek");
    const stage = el("player-stage");
    const playBtn = el("btn-player-playpause");

    const syncIcon = () => {
      const primary = activePrimaryMedia();
      playBtn.textContent = primary.paused ? "▶" : "⏸";
    };

    const onTimeUpdate = (sourceEl) => {
      if (sourceEl !== activePrimaryMedia()) return;
      syncIcon();
      if (Number.isFinite(sourceEl.duration) && sourceEl.duration > 0 && !seekingDragging) {
        seek.value = String((sourceEl.currentTime / sourceEl.duration) * 100);
        el("player-time-cur").textContent = formatPlayerTime(sourceEl.currentTime);
        el("player-time-dur").textContent = formatPlayerTime(sourceEl.duration);
      }
      if (!waitingPairedReady && hasPairedDashAudio() && !sourceEl.paused && aud.readyState >= 2 && !aud.seeking) {
        if (aud.paused) {
          aud.volume = playerVolume;
          aud.play().catch(() => {});
        } else if (
          aud.readyState >= 3 &&
          Math.abs(aud.currentTime - sourceEl.currentTime) > 0.35 &&
          Date.now() - lastDashSyncAt > 1500
        ) {
          lastDashSyncAt = Date.now();
          aud.currentTime = sourceEl.currentTime;
        }
      }
    };

    vid.addEventListener("timeupdate", () => onTimeUpdate(vid));
    aud.addEventListener("timeupdate", () => onTimeUpdate(aud));
    vid.addEventListener("canplay", tryStartPairedPlayback);
    aud.addEventListener("canplay", () => {
      tryStartPairedPlayback();
      if (!waitingPairedReady && hasPairedDashAudio() && !vid.paused && aud.paused) {
        aud.volume = playerVolume;
        aud.play().catch(() => {});
      }
    });
    vid.addEventListener("play", () => {
      syncIcon();
      if (!waitingPairedReady && hasPairedDashAudio() && aud.readyState >= 2) {
        aud.play().catch(() => {});
      }
    });
    vid.addEventListener("pause", () => {
      syncIcon();
      if (hasPairedDashAudio()) aud.pause();
    });
    vid.addEventListener("waiting", () => {
      if (!waitingPairedReady && hasPairedDashAudio()) aud.pause();
    });
    vid.addEventListener("playing", () => {
      el("player-loading").classList.add("hidden");
      if (!waitingPairedReady && hasPairedDashAudio() && aud.readyState >= 2) {
        if (Math.abs(aud.currentTime - vid.currentTime) > 0.35 && !aud.seeking) {
          aud.currentTime = vid.currentTime;
          lastDashSyncAt = Date.now();
        }
        aud.play().catch(() => {});
      }
    });
    vid.addEventListener("seeked", () => {
      if (!waitingPairedReady && hasPairedDashAudio()) {
        aud.currentTime = vid.currentTime;
        lastDashSyncAt = Date.now();
      }
    });
    aud.addEventListener("play", syncIcon);
    aud.addEventListener("pause", syncIcon);

    playBtn.addEventListener("click", togglePlayerPlayPause);

    seek.addEventListener("input", () => {
      seekingDragging = true;
    });
    seek.addEventListener("change", () => {
      seekingDragging = false;
      const primary = activePrimaryMedia();
      if (Number.isFinite(primary.duration) && primary.duration > 0) {
        const target = (Number(seek.value) / 100) * primary.duration;
        primary.currentTime = target;
        if (hasPairedDashAudio()) aud.currentTime = target;
      }
    });

    el("player-speed").addEventListener("change", (e) => {
      const rate = Number(e.target.value) || 1.0;
      vid.playbackRate = rate;
      aud.playbackRate = rate;
      showPlayerHud(`Скорость: ${rate}×`);
    });

    el("btn-player-fullscreen").addEventListener("click", () => {
      if (document.fullscreenElement) {
        document.exitFullscreen().catch(() => {});
      } else {
        stage.requestFullscreen().catch(() => {});
      }
    });

    stage.addEventListener("dblclick", (e) => {
      const rect = stage.getBoundingClientRect();
      const relX = (e.clientX - rect.left) / Math.max(1, rect.width);
      if (relX < 0.35) seekPlayerBy(-10);
      else if (relX > 0.65) seekPlayerBy(10);
      else togglePlayerPlayPause();
    });

    stage.addEventListener(
      "wheel",
      (e) => {
        e.preventDefault();
        const rect = stage.getBoundingClientRect();
        const relX = (e.clientX - rect.left) / Math.max(1, rect.width);
        const delta = e.deltaY < 0 ? 0.06 : -0.06;
        if (relX < 0.5) {
          playerBrightness = Math.max(0.35, Math.min(1.5, playerBrightness + delta));
          vid.style.filter = `brightness(${playerBrightness.toFixed(2)})`;
          showPlayerHud(`☀ Яркость ${Math.round(playerBrightness * 100)}%`);
        } else {
          playerVolume = Math.max(0, Math.min(1, playerVolume + delta));
          if (hasPairedDashAudio() || (state && state.player && state.player.is_audio)) {
            aud.volume = playerVolume;
          } else {
            vid.volume = playerVolume;
          }
          showPlayerHud(`🔊 Громкость ${Math.round(playerVolume * 100)}%`);
        }
      },
      { passive: false }
    );

    stage.addEventListener("pointerdown", (e) => {
      if (e.button !== 0) return;
      playerDragState = {
        y: e.clientY,
        isLeft: e.clientX - stage.getBoundingClientRect().left < stage.clientWidth / 2,
        startB: playerBrightness,
        startV: playerVolume,
        moved: false,
      };
    });
    window.addEventListener("pointermove", (e) => {
      if (!playerDragState) return;
      const dy = playerDragState.y - e.clientY;
      if (Math.abs(dy) < 8) return;
      playerDragState.moved = true;
      const diff = dy / 220;
      if (playerDragState.isLeft) {
        playerBrightness = Math.max(0.35, Math.min(1.5, playerDragState.startB + diff));
        vid.style.filter = `brightness(${playerBrightness.toFixed(2)})`;
        showPlayerHud(`☀ Яркость ${Math.round(playerBrightness * 100)}%`);
      } else {
        playerVolume = Math.max(0, Math.min(1, playerDragState.startV + diff));
        if (hasPairedDashAudio() || (state && state.player && state.player.is_audio)) {
          aud.volume = playerVolume;
        } else {
          vid.volume = playerVolume;
        }
        showPlayerHud(`🔊 Громкость ${Math.round(playerVolume * 100)}%`);
      }
    });
    window.addEventListener("pointerup", () => {
      playerDragState = null;
    });

    el("btn-player-close").addEventListener("click", () => {
      if (document.fullscreenElement) document.exitFullscreen().catch(() => {});
      teardownPlayerElements();
      apiCall("close_player");
    });

    el("btn-player-download").addEventListener("click", async () => {
      const videoUrl = state && state.player && state.player.video_url;
      teardownPlayerElements();
      await apiCall("close_player");
      if (videoUrl) {
        el("url-input").value = videoUrl;
        el("btn-clear-url").classList.remove("hidden");
        await apiCall("open_download_prompt", videoUrl);
      }
    });
  }

  // ── Settings Modal & OTA Updates ────────────────────────────────────────

  function openSettings() {
    if (!state) return;
    const cfg = state.config || {};
    const fillSelect = (node, options, cur) => {
      node.innerHTML = options
        .map((o) => `<option value="${esc(o.id ?? o.code)}">${esc(o.label)}</option>`)
        .join("");
      if (cur != null) node.value = String(cur);
    };

    fillSelect(el("cfg-video-audio"), state.audio_options || [], cfg.video_audio);
    fillSelect(el("cfg-music-audio"), state.audio_options || [], cfg.music_audio);
    fillSelect(el("cfg-theme"), state.theme_options || [], cfg.theme);
    fillSelect(el("cfg-cookies-browser"), state.cookies_browsers || [], cfg.cookies_browser);

    el("cfg-video-dir").value = cfg.video_dir || "";
    el("cfg-music-dir").value = cfg.music_dir || "";
    el("cfg-max-concurrent").value = String(cfg.max_concurrent || 3);
    el("cfg-proxy").value = cfg.proxy || "auto";
    el("cfg-cookies-file").value = cfg.cookies_file || "";
    el("cfg-download-subtitles").checked = Boolean(cfg.download_subtitles);
    el("cfg-sponsorblock").checked = Boolean(cfg.sponsorblock_enabled);
    el("cfg-auto-check-subs").checked = Boolean(cfg.auto_check_subscriptions);
    el("cfg-sub-interval").value = String(cfg.auto_check_interval_hours || 12);
    el("cfg-auto-dl-subs").checked = Boolean(cfg.auto_download_subscriptions);
    el("cfg-path-hint").textContent = `Файл конфигурации: ${cfg.config_path || ""}`;
    el("settings-error").classList.add("hidden");

    const backdrop = el("settings-backdrop");
    backdrop.classList.remove("hidden");
    backdrop.setAttribute("aria-hidden", "false");
    switchSettingsTab("video");
  }

  function closeSettings() {
    const backdrop = el("settings-backdrop");
    backdrop.classList.add("hidden");
    backdrop.setAttribute("aria-hidden", "true");
  }

  function switchSettingsTab(tab) {
    const order = ["video", "music", "general"];
    const idx = Math.max(0, order.indexOf(tab));
    el("tab-indicator").style.transform = `translateX(${idx * 100}%)`;
    document.querySelectorAll(".tab-btn").forEach((b) => {
      b.classList.toggle("active", b.dataset.tab === tab);
    });
    document.querySelectorAll(".tab-panel").forEach((p) => {
      p.classList.toggle("active", p.dataset.panel === tab);
    });
  }

  function renderOtaStatus(s) {
    const ota = s.app_update || {};
    const box = el("ota-status-box");
    const btn = el("btn-check-updates");
    btn.disabled = Boolean(ota.checking);
    btn.textContent = ota.checking ? "Проверяем..." : "Проверить обновления";

    if (ota.checking) {
      box.classList.remove("hidden");
      box.innerHTML = `<span>Подключаемся к GitHub Releases...</span>`;
      return;
    }
    if (ota.error) {
      box.classList.remove("hidden");
      box.innerHTML = `<span style="color: var(--error);">${esc(ota.error)}</span>`;
      return;
    }
    const rel = ota.latest;
    if (!rel) {
      box.classList.add("hidden");
      return;
    }
    box.classList.remove("hidden");
    if (ota.available) {
      box.innerHTML = `
        <strong>Доступна новая версия: ${esc(rel.tag_name)}</strong>
        ${rel.notes ? `<div class="ota-notes">${esc(rel.notes)}</div>` : ""}
        <div class="dir-row">
          ${rel.asset_url ? `<button class="btn btn-primary btn-mini" type="button" data-ext-url="${esc(rel.asset_url)}">⬇ Скачать ${esc(rel.asset_name || "обновление")}</button>` : ""}
          ${rel.html_url ? `<button class="btn btn-secondary btn-mini" type="button" data-ext-url="${esc(rel.html_url)}">Открыть релиз на GitHub</button>` : ""}
        </div>
      `;
    } else {
      box.innerHTML = `
        <span style="color: var(--success);">✓ Установлена последняя версия (${esc(rel.tag_name)})</span>
        ${rel.html_url ? `<button class="btn btn-ghost btn-mini" type="button" data-ext-url="${esc(rel.html_url)}">Страница релиза</button>` : ""}
      `;
    }
  }

  // ── Event Binding & Sync Loop ───────────────────────────────────────────

  async function triggerDownloadPrompt() {
    const raw = el("url-input").value.trim();
    const res = await apiCall("open_download_prompt", raw);
    if (res && !res.ok && res.error) showToast(res.error, "warning");
  }

  async function triggerSearch(overrideQuery) {
    const input = el("search-input");
    const query = (overrideQuery != null ? overrideQuery : input.value).trim();
    if (overrideQuery != null) {
      input.value = query;
      el("btn-clear-search").classList.toggle("hidden", !query);
    }
    historyOpen = false;
    if (discoverMode === "subscriptions") {
      switchDiscoverMode("youtube");
    }
    await apiCall("close_channel_profile");
    await apiCall("search_media", query, discoverMode === "subscriptions" ? "youtube" : discoverMode);
  }

  function bindEvents() {
    el("nav-tab-download").addEventListener("click", () => switchSection("download"));
    el("nav-tab-discover").addEventListener("click", () => {
      switchSection("discover");
      renderDiscover();
    });

    // URL input & Downloader controls
    const urlInput = el("url-input");
    const clearBtn = el("btn-clear-url");
    urlInput.addEventListener("input", () => {
      const val = urlInput.value;
      clearBtn.classList.toggle("hidden", !val.trim());
      clearTimeout(previewDebounce);
      previewDebounce = setTimeout(() => apiCall("schedule_preview", val, false), 420);
    });
    urlInput.addEventListener("keydown", (e) => {
      if (e.key === "Enter") {
        e.preventDefault();
        triggerDownloadPrompt();
      }
    });
    clearBtn.addEventListener("click", () => {
      urlInput.value = "";
      clearBtn.classList.add("hidden");
      apiCall("schedule_preview", "", true);
      urlInput.focus();
    });

    el("btn-paste").addEventListener("click", async () => {
      const res = await apiCall("paste_clipboard");
      if (res && res.ok) {
        urlInput.value = res.url;
        clearBtn.classList.remove("hidden");
      }
    });
    el("btn-download").addEventListener("click", triggerDownloadPrompt);
    el("btn-cancel").addEventListener("click", () => apiCall("cancel_downloads"));
    el("btn-open-video").addEventListener("click", () => apiCall("open_video_folder"));
    el("btn-open-music").addEventListener("click", () => apiCall("open_music_folder"));
    el("btn-clear-queue").addEventListener("click", () => apiCall("clear_finished_or_queue"));

    el("queue-list").addEventListener("click", (e) => {
      const btn = e.target.closest("button[data-act]");
      if (!btn) return;
      const id = Number(btn.dataset.id);
      if (btn.dataset.act === "folder") apiCall("open_item_folder", id);
      if (btn.dataset.act === "remove") apiCall("remove_queue_item", id);
    });

    // Discover Search & Modes
    const searchInput = el("search-input");
    const clearSearchBtn = el("btn-clear-search");
    searchInput.addEventListener("focus", () => {
      historyOpen = true;
      if (state) renderSearchHistory(state);
    });
    searchInput.addEventListener("input", () => {
      clearSearchBtn.classList.toggle("hidden", !searchInput.value.trim());
    });
    searchInput.addEventListener("keydown", (e) => {
      if (e.key === "Enter") {
        e.preventDefault();
        triggerSearch();
      }
    });
    el("btn-search-submit").addEventListener("click", () => triggerSearch());
    clearSearchBtn.addEventListener("click", () => {
      searchInput.value = "";
      clearSearchBtn.classList.add("hidden");
      searchInput.focus();
    });

    document.addEventListener("click", (e) => {
      if (!e.target.closest(".search-card")) {
        if (historyOpen) {
          historyOpen = false;
          if (state) renderSearchHistory(state);
        }
      }
    });

    el("search-history-box").addEventListener("click", (e) => {
      if (e.target.id === "btn-clear-history") {
        apiCall("clear_search_history");
        return;
      }
      const qBtn = e.target.closest("[data-hist-q]");
      if (qBtn) {
        triggerSearch(qBtn.dataset.histQ);
        return;
      }
      const delBtn = e.target.closest("[data-hist-del]");
      if (delBtn) {
        apiCall("remove_search_history", delBtn.dataset.histDel);
      }
    });

    el("quick-tags-strip").addEventListener("click", (e) => {
      if (e.target.id === "btn-open-tags-modal") {
        el("tags-backdrop").classList.remove("hidden");
        el("tags-backdrop").setAttribute("aria-hidden", "false");
        el("tag-new-input").focus();
        return;
      }
      const qBtn = e.target.closest("[data-qtag]");
      if (qBtn) triggerSearch(qBtn.dataset.qtag);
    });

    document.querySelectorAll(".mode-chip").forEach((btn) => {
      btn.addEventListener("click", async () => {
        const nextMode = btn.dataset.mode;
        await apiCall("close_channel_profile");
        switchDiscoverMode(nextMode);
        if (nextMode !== "subscriptions" && el("search-input").value.trim()) {
          triggerSearch();
        }
      });
    });

    el("btn-check-subs-top").addEventListener("click", () => apiCall("check_subscriptions_now"));

    // Discover results & Channel Profile delegation
    el("discover-body").addEventListener("click", async (e) => {
      if (e.target.id === "btn-channel-back") {
        channelTab = "latest";
        await apiCall("close_channel_profile");
        return;
      }
      if (e.target.id === "ch-tab-latest") {
        channelTab = "latest";
        renderDiscover();
        return;
      }
      if (e.target.id === "ch-tab-popular") {
        channelTab = "popular";
        renderDiscover();
        await apiCall("load_channel_popular");
        return;
      }
      if (e.target.id === "btn-channel-autodl") {
        const cid = state && state.channel && state.channel.profile && state.channel.profile.channel_id;
        if (cid) await apiCall("toggle_channel_auto_download", cid);
        return;
      }

      const autoDlBtn = e.target.closest("[data-autodl-id]");
      if (autoDlBtn) {
        e.stopPropagation();
        await apiCall("toggle_channel_auto_download", autoDlBtn.dataset.autodlId);
        return;
      }

      const subBtn = e.target.closest("[data-sub-channel]");
      if (subBtn) {
        e.stopPropagation();
        const ch = findChannelById(subBtn.dataset.subChannel);
        if (ch) await apiCall("toggle_subscribe", ch);
        return;
      }

      const openCh = e.target.closest("[data-open-channel]");
      if (openCh) {
        const ch = findChannelById(openCh.dataset.openChannel);
        if (ch) {
          channelTab = "latest";
          await apiCall("open_channel_profile", ch);
        }
        return;
      }

      const dlBtn = e.target.closest("[data-dl-url]");
      if (dlBtn) {
        e.stopPropagation();
        const targetUrl = dlBtn.dataset.dlUrl;
        el("url-input").value = targetUrl;
        el("btn-clear-url").classList.remove("hidden");
        await apiCall("open_download_prompt", targetUrl);
        return;
      }

      const playHit = e.target.closest("[data-play-item]");
      if (playHit) {
        unlockAudioOnGesture();
        const card = playHit.closest("[data-play-idx]");
        const idx = card ? Number(card.dataset.playIdx) : -1;
        const item = visibleMediaPool[idx];
        if (item) await apiCall("play_online", item);
      }
    });

    // Tags editor modal
    const openTagsModal = () => {
      el("tags-backdrop").classList.remove("hidden");
      el("tags-backdrop").setAttribute("aria-hidden", "false");
      el("tag-new-input").focus();
    };
    const closeTagsModal = () => {
      el("tags-backdrop").classList.add("hidden");
      el("tags-backdrop").setAttribute("aria-hidden", "true");
    };
    const addTagFromInput = async () => {
      const val = el("tag-new-input").value.trim();
      if (!val || !state) return;
      const cur = (state.config && state.config.custom_search_presets) || [];
      await apiCall("save_custom_search_presets", [...cur, val]);
      el("tag-new-input").value = "";
    };
    el("btn-open-tags-settings").addEventListener("click", openTagsModal);
    el("tags-backdrop").addEventListener("click", (e) => {
      if (e.target.id === "tags-backdrop") closeTagsModal();
    });
    el("tags-close-x").addEventListener("click", closeTagsModal);
    el("btn-tags-close").addEventListener("click", closeTagsModal);
    el("btn-tag-add").addEventListener("click", addTagFromInput);
    el("tag-new-input").addEventListener("keydown", (e) => {
      if (e.key === "Enter") {
        e.preventDefault();
        addTagFromInput();
      }
    });
    el("btn-tags-reset").addEventListener("click", () => {
      apiCall("save_custom_search_presets", [...DEFAULT_TAGS]);
    });
    el("tags-editor-list").addEventListener("click", (e) => {
      const del = e.target.closest("[data-del-tag]");
      if (!del || !state) return;
      const cur = (state.config && state.config.custom_search_presets) || [];
      apiCall(
        "save_custom_search_presets",
        cur.filter((t) => t !== del.dataset.delTag)
      );
    });

    // Format prompt modal
    el("prompt-backdrop").addEventListener("click", (e) => {
      if (e.target.id === "prompt-backdrop") apiCall("close_prompt");
      const chip = e.target.closest(".format-chip");
      if (!chip) return;
      const { kind, val } = chip.dataset;
      if (kind === "video") {
        selVideo.has(val) ? selVideo.delete(val) : selVideo.add(val);
      } else if (kind === "music") {
        selMusic.has(val) ? selMusic.delete(val) : selMusic.add(val);
      } else if (kind === "audio") {
        selAudio = val;
        currentAudioKey = "";
      }
      if (state) renderPrompt(state);
    });

    el("prompt-subtitles").addEventListener("change", (e) => {
      promptSubs = Boolean(e.target.checked);
    });
    el("prompt-sponsorblock").addEventListener("change", (e) => {
      promptSponsorblock = Boolean(e.target.checked);
    });

    el("playlist-list").addEventListener("change", (e) => {
      if (!e.target.matches("input[data-pl-url]")) return;
      const u = e.target.dataset.plUrl;
      if (e.target.checked) selPlaylist.add(u);
      else selPlaylist.delete(u);
      if (state) renderPrompt(state);
    });
    el("btn-load-playlist").addEventListener("click", () => apiCall("load_prompt_playlist"));
    el("btn-pl-all").addEventListener("click", () => {
      const entries = (state && state.prompt && state.prompt.playlist && state.prompt.playlist.entries) || [];
      selPlaylist = new Set(entries.map((e) => e.url));
      currentPlaylistKey = "";
      if (state) renderPrompt(state);
    });
    el("btn-pl-none").addEventListener("click", () => {
      selPlaylist.clear();
      currentPlaylistKey = "";
      if (state) renderPrompt(state);
    });

    el("btn-prompt-play").addEventListener("click", async () => {
      const p = state && state.prompt;
      if (!p || !p.target_url) return;
      unlockAudioOnGesture();
      const targetObj = {
        url: p.target_url,
        title: (p.meta && p.meta.title) || p.summary || p.target_url,
        artist: (p.meta && p.meta.channel) || "",
        duration_seconds: 0,
        is_audio: false,
      };
      await apiCall("close_prompt");
      await apiCall("play_online", targetObj);
    });

    el("prompt-close-x").addEventListener("click", () => apiCall("close_prompt"));
    el("btn-prompt-cancel").addEventListener("click", () => apiCall("close_prompt"));
    el("btn-prompt-confirm").addEventListener("click", async () => {
      const res = await apiCall(
        "confirm_download",
        [...selVideo],
        [...selMusic],
        selAudio,
        [...selPlaylist],
        promptSubs,
        promptSponsorblock
      );
      if (res && !res.ok && res.error) {
        const err = el("prompt-error");
        err.textContent = res.error;
        err.classList.remove("hidden");
      }
    });

    // Settings modal
    el("btn-settings").addEventListener("click", openSettings);
    el("settings-close-x").addEventListener("click", closeSettings);
    el("btn-settings-cancel").addEventListener("click", closeSettings);
    el("settings-backdrop").addEventListener("click", (e) => {
      if (e.target.id === "settings-backdrop") closeSettings();
    });
    document.querySelectorAll(".tab-btn").forEach((b) => {
      b.addEventListener("click", () => switchSettingsTab(b.dataset.tab));
    });

    el("btn-browse-video").addEventListener("click", async () => {
      const res = await apiCall("browse_directory", el("cfg-video-dir").value);
      if (res && res.ok) el("cfg-video-dir").value = res.path;
    });
    el("btn-browse-music").addEventListener("click", async () => {
      const res = await apiCall("browse_directory", el("cfg-music-dir").value);
      if (res && res.ok) el("cfg-music-dir").value = res.path;
    });
    el("btn-browse-cookies").addEventListener("click", async () => {
      const res = await apiCall("browse_cookies_file", el("cfg-cookies-file").value);
      if (res && res.ok) el("cfg-cookies-file").value = res.path;
    });
    el("btn-check-subs-settings").addEventListener("click", () => apiCall("check_subscriptions_now"));
    el("btn-check-updates").addEventListener("click", () => apiCall("check_app_updates"));
    el("ota-status-box").addEventListener("click", (e) => {
      const btn = e.target.closest("[data-ext-url]");
      if (btn) apiCall("open_external_url", btn.dataset.extUrl);
    });

    el("btn-settings-save").addEventListener("click", async () => {
      const payload = {
        video_audio: el("cfg-video-audio").value,
        video_dir: el("cfg-video-dir").value,
        download_subtitles: el("cfg-download-subtitles").checked,
        sponsorblock_enabled: el("cfg-sponsorblock").checked,
        music_audio: el("cfg-music-audio").value,
        music_dir: el("cfg-music-dir").value,
        max_concurrent: Number(el("cfg-max-concurrent").value),
        theme: el("cfg-theme").value,
        proxy: el("cfg-proxy").value,
        cookies_browser: el("cfg-cookies-browser").value,
        cookies_file: el("cfg-cookies-file").value,
        auto_check_subscriptions: el("cfg-auto-check-subs").checked,
        auto_check_interval_hours: Number(el("cfg-sub-interval").value),
        auto_download_subscriptions: el("cfg-auto-dl-subs").checked,
      };
      const res = await apiCall("save_settings", payload);
      if (res && !res.ok && res.error) {
        const err = el("settings-error");
        err.textContent = res.error;
        err.classList.remove("hidden");
      } else {
        closeSettings();
      }
    });

    bindPlayerEngine();

    // Global hotkeys
    document.addEventListener("keydown", (e) => {
      const playerOpen = !el("player-backdrop").classList.contains("hidden");
      const promptOpen = !el("prompt-backdrop").classList.contains("hidden");
      const settingsOpen = !el("settings-backdrop").classList.contains("hidden");
      const tagsOpen = !el("tags-backdrop").classList.contains("hidden");

      if (e.key === "Escape") {
        if (playerOpen) {
          teardownPlayerElements();
          apiCall("close_player");
        } else if (tagsOpen) closeTagsModal();
        else if (promptOpen) apiCall("close_prompt");
        else if (settingsOpen) closeSettings();
        return;
      }

      if (playerOpen) {
        if (e.key === " " || e.key === "k" || e.key === "K") {
          e.preventDefault();
          togglePlayerPlayPause();
        } else if (e.key === "ArrowLeft") {
          e.preventDefault();
          seekPlayerBy(-10);
        } else if (e.key === "ArrowRight") {
          e.preventDefault();
          seekPlayerBy(10);
        } else if (e.key === "f" || e.key === "F") {
          e.preventDefault();
          el("btn-player-fullscreen").click();
        }
        return;
      }

      if (promptOpen || settingsOpen || tagsOpen) return;
      const activeTag = document.activeElement && document.activeElement.tagName;
      if (activeTag === "INPUT" || activeTag === "SELECT" || activeTag === "TEXTAREA") return;

      const k = e.key.toLowerCase();
      if (k === "s") {
        e.preventDefault();
        openSettings();
      } else if (k === "o") {
        e.preventDefault();
        apiCall("open_video_folder");
      } else if (k === "m") {
        e.preventDefault();
        apiCall("open_music_folder");
      } else if (k === "c") {
        e.preventDefault();
        apiCall("cancel_downloads");
      } else if (k === "v") {
        e.preventDefault();
        el("btn-paste").click();
      }
    });
  }

  async function syncLoop() {
    try {
      const next = await apiCall("get_state", lastVersion);
      if (next && !next.unchanged) {
        state = next;
        lastVersion = next.version;
        renderMain(state);
        renderPrompt(state);
        renderDiscover();
        renderPlayer(state);
        renderOtaStatus(state);

        if (state.toast && state.toast.id !== lastToastId) {
          lastToastId = state.toast.id;
          showToast(state.toast.message, state.toast.severity);
        }
      }
    } catch (_) {
      // ignore transient shutdown poll errors
    } finally {
      pollingTimer = setTimeout(syncLoop, 180);
    }
  }

  function startApp() {
    bindEvents();
    syncLoop();
    setInterval(() => apiCall("check_auto_clipboard"), 1200);
  }

  if (hasApi()) {
    startApp();
  } else {
    window.addEventListener("pywebviewready", startApp, { once: true });
  }
})();
