"use strict";

(() => {
  const { invoke } = window.__TAURI__.core;
  const { listen } = window.__TAURI__.event;

  const el = (id) => document.getElementById(id);
  const DEFAULT_TAGS = ["Музыка", "Подкасты", "Lo-Fi", "Игры", "Новинки"];

  const THEMES = {
    "nothing-os": { bg: "#000000", surface: "#0E0E10", panel: "#18181B", text: "#F4F4F5", muted: "#A1A1AA", primary: "#FF2A32", primary_glow: "rgba(255, 42, 50, 0.35)", accent: "#F4F4F5", border: "#2F2F36", success: "#22C55E", warning: "#F59E0B", error: "#EF4444", btn_fg: "#FFFFFF" },
    "tokyo-night": { bg: "#1A1B26", surface: "#1F2335", panel: "#292E42", text: "#C0CAF5", muted: "#7AA2F7", primary: "#7AA2F7", primary_glow: "rgba(122, 162, 247, 0.35)", accent: "#BB9AF7", border: "#3B4261", success: "#9ECE6A", warning: "#E0AF68", error: "#F7768E", btn_fg: "#15161E" },
    "crimson-black": { bg: "#080506", surface: "#14090C", panel: "#231015", text: "#F8EDEB", muted: "#FDA4AF", primary: "#EF233C", primary_glow: "rgba(239, 35, 60, 0.35)", accent: "#FF5A6E", border: "#5C141A", success: "#4ADE80", warning: "#FBBF24", error: "#FF4D5E", btn_fg: "#FFFFFF" },
    "material-3": { bg: "#141218", surface: "#1D1B20", panel: "#2B2930", text: "#E6E0E9", muted: "#CCC2DC", primary: "#D0BCFF", primary_glow: "rgba(208, 188, 255, 0.32)", accent: "#EFB8C8", border: "#49454F", success: "#A8DAB5", warning: "#FDE293", error: "#F2B8B5", btn_fg: "#381E72" },
    "material-3-light": { bg: "#FEF7FF", surface: "#F3EDF7", panel: "#E6E0E9", text: "#1D1B20", muted: "#625B71", primary: "#6750A4", primary_glow: "rgba(103, 80, 164, 0.25)", accent: "#7D5260", border: "#CAC4D0", success: "#146C2E", warning: "#9A5B00", error: "#B3261E", btn_fg: "#FFFFFF" },
    "catppuccin-mocha": { bg: "#1E1E2E", surface: "#181825", panel: "#313244", text: "#CDD6F4", muted: "#A6ADC8", primary: "#CBA6F7", primary_glow: "rgba(203, 166, 247, 0.32)", accent: "#89B4FA", border: "#45475A", success: "#A6E3A1", warning: "#F9E2AF", error: "#F38BA8", btn_fg: "#11111B" },
    "dracula": { bg: "#282A36", surface: "#21222C", panel: "#343746", text: "#F8F8F2", muted: "#B6B8D6", primary: "#BD93F9", primary_glow: "rgba(189, 147, 249, 0.32)", accent: "#FF79C6", border: "#44475A", success: "#50FA7B", warning: "#F1FA8C", error: "#FF5555", btn_fg: "#1E1F29" },
    "nord": { bg: "#2E3440", surface: "#3B4252", panel: "#434C5E", text: "#ECEFF4", muted: "#D8DEE9", primary: "#88C0D0", primary_glow: "rgba(136, 192, 208, 0.32)", accent: "#81A1C1", border: "#4C566A", success: "#A3BE8C", warning: "#EBCB8B", error: "#BF616A", btn_fg: "#2E3440" },
    "gruvbox": { bg: "#1D2021", surface: "#282828", panel: "#3C3836", text: "#EBDBB2", muted: "#BDAE93", primary: "#FE8019", primary_glow: "rgba(254, 128, 25, 0.32)", accent: "#FABD2F", border: "#504945", success: "#B8BB26", warning: "#FABD2F", error: "#FB4934", btn_fg: "#1D2021" },
    "matrix-cyber": { bg: "#030804", surface: "#09130B", panel: "#112214", text: "#D7F9DF", muted: "#69F0AE", primary: "#00E676", primary_glow: "rgba(0, 230, 118, 0.32)", accent: "#00FFA3", border: "#1B5E20", success: "#00E676", warning: "#FFD54F", error: "#FF5252", btn_fg: "#030804" },
  };

  const VIDEO_QUALS = [
    ["360p", "360p"], ["640x480", "640×480"], ["720p", "720p"],
    ["1080p", "1080p"], ["1440p", "2K"], ["2160p", "4K"], ["max", "Макс MP4"],
    ["h264_30","H.264 · ≤30 FPS"],
    ["h264_60","H.264 · 48–60 FPS"],
    ["vp9_30","VP9 · ≤30 FPS"],
    ["vp9_60","VP9 · 48–60 FPS"],
    ["av1_30","AV1 · ≤30 FPS"],
    ["av1_60","AV1 · 48–60 FPS"],

  ];
  const MUSIC_QUALS = [
    ["audio_mp3", "MP3"], ["audio_flac", "FLAC"], ["audio_m4a", "M4A"], ["audio_opus", "OPUS"], ["audio_source","Исходный"],
  ];
  const EQ_BANDS_HZ = [32, 64, 125, 250, 500, 1000, 2000, 4000, 8000, 16000];
  const EQ_PRESETS = {
    normal: { label: "Обычный", bands: [0, 0, 0, 0, 0, 0, 0, 0, 0, 0] },
    bass: { label: "Bass Boost", bands: [7, 6, 4.5, 2, 0, 0, 1, 2, 2.5, 2] },
    rock: { label: "Рок", bands: [4.5, 3, 1.5, -1, -1.5, 0.5, 2.5, 4, 5, 4.5] },
    pop: { label: "Поп", bands: [-1.5, 1.5, 3.5, 4, 2, -1, -1.5, 1, 2.5, 3] },
    electronic: { label: "Электроника", bands: [5.5, 4.5, 2, 0, -2, 1.5, 0.5, 3.5, 5, 5.5] },
    vocal: { label: "Вокал", bands: [-3, -2, 0, 2.5, 4.5, 5, 4, 2, 0, -1] },
  };

  const FALLBACK_AVATAR =
    "data:image/svg+xml;utf8," +
    encodeURIComponent(
      '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64"><rect width="64" height="64" rx="14" fill="#18181b"/><circle cx="32" cy="32" r="14" fill="#ff2a32" opacity="0.25"/><path d="M27 22v20l15-10z" fill="#f4f4f5"/></svg>'
    );

  let state = null;
  let lastVersion = 0;
  let lastToastId = 0;
  let refreshTimer = null;
  let previewTimer = null;

  // UI View state
  let activeVideoTab = "download"; // "download" | "discover" | "library"
  let activeVideoMode = "youtube"; // "youtube" | "authors" | "subscriptions"
  let channelTab = "latest";
  let historyOpen = false;

  let activeMusicTab = "search"; // "search" | "library" | "queue"
  let activeMusicSource = "music_all"; // "music_all" | "music_tracks" | "music_artists" | "music_albums"
  let musicArtistTab = "popular"; // "popular" | "latest" | "albums"
  let activeLibFilter = "all"; // "all" | "favorites" | "playlists"
  let openPlaylistId = null;

  // Format prompt & source probe state
  let selVideo = new Set(["max"]);
  let selMusic = new Set();
  let selAudio = "__use_settings__";
  let selPlaylist = new Set();
  let promptSubs = false;
  let promptSponsor = true;
  let currentPromptId = 0;
  let promptAutoFallbackAppliedId = 0;
  let currentPlaylistKey = "";
  let currentAudioKey = "";
  let currentProbeId = 0;
  let selectedProbeIdx = 0;

  // Music Mini-Player + Web Audio EQ state
  let musicQueue = []; // array of track objects
  let musicIdx = -1;
  let musicHistory = []; // navigation history for previous in shuffle/queue
  let playReqSeq = 0; // sequence token to prevent async race on rapid next/prev
  let crossfadeReqSeq = 0; // sequence token dedicated to crossfade cancellation
  let activeDeck = 0; // 0 = music-audio-el, 1 = music-audio-xfade (2.3 crossfade)
  let crossfadeTimer = null;
  let crossfadeArmedForIdx = -1;
  let waveInFlightPromise = null;
  let wavePrefetchedForIdx = -1;
  let musicShuffle = false;
  let musicRepeat = "off"; // "off" | "all" | "one"
  let musicSeekDragging = false;
  let eqPreset = "normal";
  let eqBands = [0, 0, 0, 0, 0, 0, 0, 0, 0, 0];
  let audioCtx = null;
  let audioFilters = [];
  let audioCompressor = null;
  let audioMasterGain = null;
  let audioAnalyser = null;
  let visualizerRafId = null;
  let audioGraphReady = false;
  let currentEditIdentity = null;
  let currentPickIdentity = null;
  let currentEditTrackPath = null;
  let currentPlPickTrackPath = null;
  let currentPlPickOnlineTrack = null;
  let lastNonZeroPlayerVol = 1;

  // Online/Local Video Player state
  let loadedVideoSrc = "";
  let currentVideoKey = "";
  let currentVideoUrls = [];
  let currentVideoSubIdx = 0;
  let waitingDashAudio = false;
  let dashPausedForAudio = false;
  let videoSubsCues = [];
  let subReqSeq = 0;
  let videoSeekDragging = false;
  let videoHudTimer = null;
  let lastVideoPosSavedAt = 0;
  let playerLocalMediaError = "";

  // Potok (Beta), Stats & Gapless/Crossfade state
  let potokMood = "all";
  let potokHistoryKeys = new Set();
  let shufflePlayedIndices = new Set();
  let pendingShuffledNextIdx = -1;
  let pendingShuffleCycleReset = false;
  let gaplessPreloadedForIdx = -1;
  let currentTrackStatSentKey = "";
  let currentTrackStatSeconds = 0;
  let crossfadeTargetVol = 0.9;
  let lanProbeManifest = null;
  let lanSelectedPullIndices = new Set();
  let lanProbeSeq = 0;
  let lanPullInFlight = false;
  let lanSyncStarting = false;
  let lanSyncError = "";
  let lastSyncedEqSig = "";
  let prevMusicLibCount = 0;

  // Queue vs History sub-tabs + Synced Lyrics + Editor + SMTC + Mini/Clipboard (v1.2.0)
  let videoQueuePane = "queue"; // "queue" | "history"
  let musicQueuePane = "queue"; // "queue" | "history"
  let lyricsTrack = null;
  let lyricsData = null;
  let lyricsReqSeq = 0;
  let lyricsDetached = false;
  let lyricsDrafts = new Map();
  const draftKey = (t) => {
    if (!t) return null;
    if (t.path) return `path:${normPathKey(t.path)}::${t.file_identity || t.id || ""}`;
    return t.url || t.id || null;
  };
  function migrateDraftKey(oldTr, newTr) {
    const oldK = draftKey(oldTr);
    const newK = draftKey(newTr);
    if (!oldK || !newK || oldK === newK) return;
    if (lyricsDrafts.has(oldK) && !lyricsDrafts.has(newK)) {
      lyricsDrafts.set(newK, lyricsDrafts.get(oldK));
      lyricsDrafts.delete(oldK);
    }
  }
  function rememberDraft() {
    if (lyricsDraftDirty && draftKey(lyricsTrack)) {
      lyricsDrafts.set(draftKey(lyricsTrack), el("lyrics-editor-textarea").value);
    }
  }
  let firstRenderSucceeded = false;
  let startupConfirmed = false;
  let startupConfirmPromise = null;
  let lyricsDraftDirty = false;
  let lyricsForceRefresh = false;
  let activeLyricIdx = -1;
  let lyricsEditMode = false;
  let lrcSyncLineIdx = 0;
  let lanSyncTab = "send";
  let compactMiniMode = false;
  let clipboardDismissedUrl = "";
  let pendingClipboardUrl = "";
  let lastSmtcSyncMs = 0;

  const esc = (s) =>
    String(s ?? "")
      .replaceAll("&", "&amp;")
      .replaceAll("<", "&lt;")
      .replaceAll(">", "&gt;")
      .replaceAll('"', "&quot;")
      .replaceAll("'", "&#39;");

  function fmtTime(sec) {
    if (!Number.isFinite(sec) || sec < 0) return "0:00";
    const t = Math.floor(sec);
    const h = Math.floor(t / 3600);
    const m = Math.floor((t % 3600) / 60);
    const s = t % 60;
    const p = (n) => String(n).padStart(2, "0");
    return h > 0 ? `${h}:${p(m)}:${p(s)}` : `${m}:${p(s)}`;
  }

  function fmtBytes(bytes) {
    if (!bytes) return "";
    if (bytes >= 1048576) return `${(bytes / 1048576).toFixed(1)} МБ`;
    return `${Math.max(1, Math.round(bytes / 1024))} КБ`;
  }

  function showToast(msg, severity = "info") {
    if (!msg) return;
    const c = el("toast-container");
    const n = document.createElement("div");
    n.className = `toast ${severity}`;
    n.textContent = msg;
    c.appendChild(n);
    setTimeout(() => n.remove(), 3400);
  }

  function applyTheme(themeId) {
    const pal = THEMES[themeId] || THEMES["nothing-os"];
    const root = document.documentElement;
    for (const [k, v] of Object.entries(pal)) {
      root.style.setProperty(`--${k.replaceAll("_", "-")}`, v);
    }
  }

  async function call(cmd, args = {}) {
    try {
      const res = await invoke(cmd, args);
      if (res && typeof res === "object" && "config" in res) {
        applyState(res);
      }
      return res;
    } catch (e) {
      showToast(String(e), "error");
      return null;
    }
  }

  async function refreshState() {
    try {
      const s = await invoke("get_state");
      const ok = applyState(s);
      if (ok && firstRenderSucceeded && !startupConfirmed) {
        void confirmUpdateStartupWithRetry();
      }
      return ok;
    } catch (err) {
      console.error("refreshState failed:", err);
      return false;
    }
  }

  async function confirmUpdateStartupWithRetry(maxAttempts = 6, delayMs = 250) {
    if (!firstRenderSucceeded || startupConfirmed) return startupConfirmed;
    if (startupConfirmPromise) return startupConfirmPromise;
    startupConfirmPromise = (async () => {
      for (let attempt = 0; attempt < maxAttempts; attempt++) {
        if (!firstRenderSucceeded) return false;
        try {
          await invoke("confirm_update_startup");
          startupConfirmed = true;
          return true;
        } catch (err) {
          if (attempt + 1 < maxAttempts) {
            await new Promise((r) => setTimeout(r, delayMs));
          } else {
            console.error("confirm_update_startup failed:", err);
          }
        }
      }
      return false;
    })();
    try {
      return await startupConfirmPromise;
    } finally {
      startupConfirmPromise = null;
    }
  }

  async function bootstrapInitialStateAndConfirm(maxAttempts = 6, delayMs = 250) {
    for (let attempt = 0; attempt < maxAttempts; attempt++) {
      let snap;
      try {
        snap = await invoke("get_state");
      } catch (err) {
        if (attempt + 1 < maxAttempts) {
          await new Promise((r) => setTimeout(r, delayMs));
          continue;
        }
        console.error("Initial get_state failed:", err);
        return false;
      }
      try {
        const rendered = applyState(snap);
        if (!rendered || !firstRenderSucceeded) return false;
      } catch (renderErr) {
        firstRenderSucceeded = false;
        console.error("Initial render failed; startup NOT confirmed:", renderErr);
        return false;
      }
      return await confirmUpdateStartupWithRetry(maxAttempts, delayMs);
    }
    return false;
  }

  function scheduleRefresh() {
    if (refreshTimer) return;
    refreshTimer = setTimeout(() => {
      refreshTimer = null;
      refreshState();
    }, 65);
  }

  // ── Top Section & Sub-tab Switching ────────────────────────────────────

  function updateSectionUi(section) {
    const isMusic = section === "music";
    el("section-btn-video").classList.toggle("active", !isMusic);
    el("section-btn-music").classList.toggle("active", isMusic);
    el("workspace-video").classList.toggle("active", !isMusic);
    el("workspace-music").classList.toggle("active", isMusic);
  }

  function switchVideoTab(tab) {
    activeVideoTab = tab;
    document.querySelectorAll("[data-video-tab]").forEach((b) => {
      b.classList.toggle("active", b.dataset.videoTab === tab);
    });
    el("video-tab-download").classList.toggle("active", tab === "download");
    el("video-tab-discover").classList.toggle("active", tab === "discover");
    el("video-tab-library").classList.toggle("active", tab === "library");
  }

  function switchVideoDiscoverMode(mode) {
    activeVideoMode = mode;
    document.querySelectorAll("[data-vmode]").forEach((b) => {
      b.classList.toggle("active", b.dataset.vmode === mode);
    });
    el("btn-check-subs-top").classList.toggle("hidden", mode !== "subscriptions");
    if (state?.channel?.open) {
      state.channel.open = false;
      void call("close_channel_profile");
    }
    renderVideoDiscover();
  }

  function switchMusicTab(tab) {
    activeMusicTab = tab;
    document.querySelectorAll("[data-music-tab]").forEach((b) => {
      b.classList.toggle("active", b.dataset.musicTab === tab);
    });
    el("music-tab-search").classList.toggle("active", tab === "search");
    el("music-tab-library").classList.toggle("active", tab === "library");
    el("music-tab-queue").classList.toggle("active", tab === "queue");
  }

  function switchMusicSource(src) {
    activeMusicSource = src;
    document.querySelectorAll("[data-msource]").forEach((b) => {
      b.classList.toggle("active", b.dataset.msource === src);
    });
    if (state?.music_artist?.open) {
      state.music_artist.open = false;
      renderMusicSearch(state);
      void call("close_music_artist");
    }
    const q = (el("music-search-input")?.value || "").trim();
    if (q) {
      void call("search_media", { query: q, mode: src });
    }
  }

  // ── Web Audio 10-Band EQ & Music Mini-Player ───────────────────────────

  function curAudio() {
    return el(activeDeck === 0 ? "music-audio-el" : "music-audio-xfade") || el("music-audio-el");
  }

  function altAudio() {
    return el(activeDeck === 0 ? "music-audio-xfade" : "music-audio-el");
  }

  function updateCompressorSettings() {
    if (!audioCompressor || !audioMasterGain || !audioCtx) return;
    const norm = Boolean(state && state.config && state.config.normalize_volume);
    if (norm) {
      audioCompressor.threshold.setTargetAtTime(-16, audioCtx.currentTime, 0.05);
      audioCompressor.ratio.setTargetAtTime(4.5, audioCtx.currentTime, 0.05);
      audioMasterGain.gain.setTargetAtTime(1.18, audioCtx.currentTime, 0.05);
    } else {
      audioCompressor.threshold.setTargetAtTime(-1.5, audioCtx.currentTime, 0.05);
      audioCompressor.ratio.setTargetAtTime(12, audioCtx.currentTime, 0.05);
      audioMasterGain.gain.setTargetAtTime(1.0, audioCtx.currentTime, 0.05);
    }
  }

  function startVisualizerLoop() {
    if (visualizerRafId || !audioAnalyser) return;
    const canvas = el("mp-visualizer");
    if (!canvas) return;
    const ctx = canvas.getContext("2d");
    const bins = new Uint8Array(audioAnalyser.frequencyBinCount);
    const draw = () => {
      const aud = curAudio();
      if (!aud || aud.paused || !audioAnalyser || compactMiniMode) {
        ctx.clearRect(0, 0, canvas.width, canvas.height);
        visualizerRafId = null;
        return;
      }
      audioAnalyser.getByteFrequencyData(bins);
      ctx.clearRect(0, 0, canvas.width, canvas.height);
      const count = 14;
      const barW = Math.floor((canvas.width - (count - 1) * 2) / count);
      const primary = getComputedStyle(document.documentElement).getPropertyValue("--primary").trim() || "#ff2a32";
      ctx.fillStyle = primary;
      for (let i = 0; i < count; i++) {
        const val = bins[Math.min(bins.length - 1, i + 1)] || 0;
        const h = Math.max(3, Math.round((val / 255) * (canvas.height - 2)));
        const x = i * (barW + 2);
        const y = canvas.height - h;
        ctx.fillRect(x, y, barW, h);
      }
      visualizerRafId = requestAnimationFrame(draw);
    };
    visualizerRafId = requestAnimationFrame(draw);
  }

  function ensureAudioGraph() {
    if (audioGraphReady) return;
    const audioEl = el("music-audio-el");
    const audioXfade = el("music-audio-xfade");
    if (!audioEl) return;
    try {
      const AC = window.AudioContext || window.webkitAudioContext;
      audioCtx = new AC();
      audioFilters = EQ_BANDS_HZ.map((freq, idx) => {
        const f = audioCtx.createBiquadFilter();
        f.type = idx === 0 ? "lowshelf" : idx === EQ_BANDS_HZ.length - 1 ? "highshelf" : "peaking";
        f.frequency.value = freq;
        f.Q.value = 1.2;
        f.gain.value = Number(eqBands[idx] || 0);
        return f;
      });
      for (let i = 0; i < audioFilters.length - 1; i++) {
        audioFilters[i].connect(audioFilters[i + 1]);
      }
      audioCompressor = audioCtx.createDynamicsCompressor();
      audioMasterGain = audioCtx.createGain();
      audioAnalyser = audioCtx.createAnalyser();
      audioAnalyser.fftSize = 64;
      // Gain drives into compressor acting as output limiter to prevent digital clipping
      audioFilters[audioFilters.length - 1].connect(audioMasterGain);
      audioMasterGain.connect(audioCompressor);
      audioCompressor.connect(audioAnalyser);
      audioAnalyser.connect(audioCtx.destination);

      const srcA = audioCtx.createMediaElementSource(audioEl);
      srcA.connect(audioFilters[0]);
      if (audioXfade) {
        const srcB = audioCtx.createMediaElementSource(audioXfade);
        srcB.connect(audioFilters[0]);
      }
      audioGraphReady = true;
      updateCompressorSettings();
    } catch (_) {}
  }

  function applyEqGains() {
    audioFilters.forEach((f, idx) => {
      f.gain.value = Number(eqBands[idx] || 0);
    });
  }

  function renderEqModal() {
    const customList = (state && state.config && state.config.custom_eq_presets) || [];
    const builtInHtml = Object.entries(EQ_PRESETS)
      .map(
        ([k, p]) =>
          `<button class="format-chip ${eqPreset === k ? "selected" : ""}" data-eq-preset="${k}" type="button">${esc(p.label)}</button>`
      )
      .join("");
    const customHtml = customList
      .map((cp) => {
        const key = `user:${cp.name}`;
        return `<span class="history-chip ${eqPreset === key ? "selected" : ""}" style="${eqPreset === key ? "border-color:var(--primary)" : ""}"><button class="history-chip-text" data-eq-custom="${esc(cp.name)}" type="button">★ ${esc(cp.name)}</button><button class="history-chip-del" data-eq-del-custom="${esc(cp.name)}" type="button" title="Удалить">✕</button></span>`;
      })
      .join("");
    el("eq-presets-row").innerHTML = builtInHtml + customHtml;
    el("eq-sliders-grid").innerHTML = EQ_BANDS_HZ.map((hz, i) => {
      const lbl = hz >= 1000 ? `${hz / 1000}k` : `${hz}`;
      const val = Number(eqBands[i] || 0).toFixed(1);
      return `
        <div class="eq-band-col">
          <span class="eq-band-val">${val > 0 ? "+" + val : val}</span>
          <input class="eq-slider-vert" type="range" min="-12" max="12" step="0.5" value="${eqBands[i] || 0}" data-eq-idx="${i}" />
          <span class="eq-band-lbl">${lbl}</span>
        </div>
      `;
    }).join("");
  }

  function isWaveEnabled() {
    return !state || !state.config || state.config.auto_mix_wave !== false;
  }

  function updateQueueBadge() {
    const btn = el("mp-queue-btn");
    if (btn) btn.textContent = `≡ ${musicQueue.length}`;
    if (!el("upnext-backdrop").classList.contains("hidden")) {
      renderUpNextModal();
    }
  }

  function updateMiniTransportState() {
    const shBtn = el("mp-shuffle");
    const rpBtn = el("mp-repeat");
    const rpOne = el("mp-repeat-one");
    const waveBtn = el("mp-wave-btn");
    const prevBtn = el("mp-prev");
    const nextBtn = el("mp-next");
    if (shBtn) {
      shBtn.classList.toggle("active", musicShuffle);
      shBtn.setAttribute("aria-pressed", musicShuffle ? "true" : "false");
      shBtn.title = musicShuffle ? "Перемешать: вкл" : "Перемешать: выкл";
    }
    if (rpBtn) {
      const rpActive = musicRepeat !== "off";
      rpBtn.classList.toggle("active", rpActive);
      rpBtn.setAttribute("aria-pressed", rpActive ? "true" : "false");
      rpBtn.title = musicRepeat === "one" ? "Повтор: один трек" : musicRepeat === "all" ? "Повтор: вся очередь" : "Повтор: выкл";
      if (rpOne) rpOne.classList.toggle("hidden", musicRepeat !== "one");
    }
    if (waveBtn) {
      const wOn = isWaveEnabled();
      waveBtn.classList.toggle("active", wOn);
      waveBtn.style.borderColor = wOn ? "var(--primary)" : "";
      waveBtn.style.color = wOn ? "var(--primary)" : "";
    }
    const hasQueue = musicQueue.length > 0;
    const canAdvance = musicQueue.length > 1 || musicRepeat !== "off" || isWaveEnabled();
    if (prevBtn) {
      prevBtn.disabled = !hasQueue;
      prevBtn.title = musicQueue.length > 1 ? "Предыдущий трек" : "Сначала";
    }
    if (nextBtn) {
      nextBtn.disabled = !hasQueue || !canAdvance;
      nextBtn.title = musicQueue.length > 1 ? "Следующий трек" : (isWaveEnabled() ? "Следующий (Поток Beta)" : "Повторить трек");
    }
    updateQueueBadge();
  }

  function stopCrossfadeTransition() {
    crossfadeReqSeq += 1;
    if (crossfadeTimer) {
      clearInterval(crossfadeTimer);
      crossfadeTimer = null;
    }
    const targetVol = Number(el("mp-vol")?.value || 0.9);
    const active = curAudio();
    if (active) active.volume = targetVol;
    const standby = altAudio();
    if (standby) {
      try {
        standby.pause();
        standby.currentTime = 0;
      } catch (_) {}
      standby.volume = targetVol;
    }
  }

  function renderUpNextModal() {
    const badge = el("upnext-count-badge");
    const list = el("upnext-list");
    if (!badge || !list) return;
    badge.textContent = `В очереди: ${musicQueue.length}`;
    if (!musicQueue.length) {
      list.innerHTML = `<div class="empty-state">Очередь воспроизведения пуста. Выберите треки в Поиске или Медиатеке.</div>`;
      return;
    }
    list.innerHTML = musicQueue
      .map((tr, i) => {
        const isNow = i === musicIdx;
        return `
          <div class="upnext-row ${isNow ? "active" : ""}">
            <img class="upnext-cover" src="${esc(tr.cover_url || tr.thumbnail_url || FALLBACK_AVATAR)}" alt="" />
            <div class="upnext-meta">
              <div class="upnext-title">${isNow ? "▶ " : ""}${esc(tr.title || "Без названия")}</div>
              <div class="upnext-sub">${esc(tr.artist || "—")}${tr.duration_label ? " · " + esc(tr.duration_label) : ""}</div>
            </div>
            <div class="pane-actions">
              ${!isNow ? `<button class="btn btn-accent-outline btn-mini" type="button" data-qplay="${i}" title="Включить">▶</button>` : `<span class="src-badge lrc">Играет</span>`}
              ${i > 0 ? `<button class="q-icon-btn" type="button" data-qmove="${i}:-1" title="Выше">▲</button>` : ""}
              ${i + 1 < musicQueue.length ? `<button class="q-icon-btn" type="button" data-qmove="${i}:1" title="Ниже">▼</button>` : ""}
              <button class="q-icon-btn" type="button" data-qrem="${i}" title="Убрать из очереди">✕</button>
            </div>
          </div>
        `;
      })
      .join("");
  }

  function insertPlayNextTrack(tr) {
    if (!tr) return;
    const copy = { ...tr };
    if (!musicQueue.length || musicIdx < 0) {
      void playMusicTrackAt(0, [copy]);
      showToast(`Играет сейчас: ${copy.title}`, "success");
      return;
    }
    const insertPos = musicIdx + 1;
    musicQueue.splice(insertPos, 0, copy);
    musicHistory = musicHistory.map((h) => (h >= insertPos ? h + 1 : h));
    const shiftedShuf = new Set();
    for (const idx of shufflePlayedIndices) {
      shiftedShuf.add(idx >= insertPos ? idx + 1 : idx);
    }
    shufflePlayedIndices = shiftedShuf;
    pendingShuffledNextIdx = -1;
    crossfadeReqSeq += 1;
    crossfadeArmedForIdx = -1;
    wavePrefetchedForIdx = -1;
    gaplessPreloadedForIdx = -1;
    updateMiniTransportState();
    showToast(`Играет следующим: ${copy.title}`, "success");
  }

  function enqueueTrackEnd(tr) {
    if (!tr) return;
    const copy = { ...tr };
    if (!musicQueue.length || musicIdx < 0) {
      void playMusicTrackAt(0, [copy]);
      showToast(`Добавлено и запущено: ${copy.title}`, "success");
      return;
    }
    musicQueue.push(copy);
    updateMiniTransportState();
    showToast(`Добавлено в очередь: ${copy.title}`, "info");
  }

  function trackKeyForDedupe(tr) {
    if (!tr) return "";
    const a = String(tr.artist || "").replace(/Локальная медиатека/gi, "").trim().toLowerCase();
    const t = String(tr.title || "").trim().toLowerCase();
    if (t) return `${a}::${t}`;
    return String(tr.id || tr.url || tr.path || "").toLowerCase();
  }

  let waveReqId = 0;

  function fetchAndAppendWave(seedTrack, notify = true, seedless = false) {
    const forceNew = Boolean(seedless || !seedTrack);
    if (!forceNew && waveInFlightPromise) return waveInFlightPromise;
    const myWaveSeq = ++waveReqId;
    const promise = (async () => {
      try {
        const excludeSet = new Set(potokHistoryKeys);
        for (const q of musicQueue) {
          if (q.id) excludeSet.add(String(q.id));
          const tk = trackKeyForDedupe(q);
          if (tk) excludeSet.add(tk);
        }
        const tracks = await invoke("fetch_radio_tracks", {
          videoId: (seedTrack && (seedTrack.id || seedTrack.url)) || "",
          title: (seedTrack && seedTrack.title) || null,
          artist: (seedTrack && seedTrack.artist) || null,
          durationSeconds: (seedTrack && seedTrack.duration_seconds) || null,
          mood: potokMood || "all",
          seedless: forceNew,
          excludeIds: [...excludeSet].slice(0, 120),
        });
        if (myWaveSeq !== waveReqId) return { added: 0, firstAddedIdx: -1 };
        const existingKeys = new Set(musicQueue.flatMap((q) => [q.id, q.url, q.path, trackKeyForDedupe(q)].filter(Boolean)));
        let added = 0;
        let firstAddedIdx = -1;
        for (const t of tracks || []) {
          const k1 = t.id || t.url;
          const k2 = trackKeyForDedupe(t);
          if (!existingKeys.has(k1) && !existingKeys.has(k2) && !potokHistoryKeys.has(k1) && !potokHistoryKeys.has(k2)) {
            existingKeys.add(k1);
            existingKeys.add(k2);
            potokHistoryKeys.add(k1);
            potokHistoryKeys.add(k2);
            if (firstAddedIdx < 0) firstAddedIdx = musicQueue.length;
            musicQueue.push({ ...t, is_local: false });
            added += 1;
          }
        }
        while (potokHistoryKeys.size > 300) {
          const oldest = potokHistoryKeys.values().next().value;
          if (oldest === undefined) break;
          potokHistoryKeys.delete(oldest);
        }
        if (added > 0) {
          updateMiniTransportState();
          if (notify) showToast(`🌊 Поток (Beta): добавлено ${added} похожих треков`, "success");
        } else if (notify) {
          showToast("🌊 Поток (Beta): новых подходящих треков не найдено", "info");
        }
        return { added, firstAddedIdx };
      } catch (e) {
        if (myWaveSeq === waveReqId && notify) showToast(`Поток (Beta): ${e}`, "warning");
        return { added: 0, firstAddedIdx: -1 };
      } finally {
        if (waveInFlightPromise === promise) {
          waveInFlightPromise = null;
        }
      }
    })();
    waveInFlightPromise = promise;
    return promise;
  }

  function applyLoadedTrackUi(tr) {
    el("music-miniplayer").classList.remove("hidden");
    el("mp-cover").src = tr.cover_url || tr.thumbnail_url || FALLBACK_AVATAR;
    el("mp-title").textContent = tr.title || "Без названия";
    el("mp-artist").textContent = `${tr.artist || "—"} ${tr.source ? "· " + tr.source.toUpperCase() : ""}`;
    el("mp-seek").value = "0";
    el("mp-cur-time").textContent = "0:00";
    el("mp-dur-time").textContent = tr.duration_label || fmtTime(tr.duration_seconds || 0);
    updateMiniFavIcon();
    updateMiniTransportState();
  }

  async function resolveTrackStreamUrl(tr) {
    if (tr.stream_url) return tr.stream_url;
    const res = await invoke("resolve_music_play_url", { track: tr });
    if (!res || !res.stream_url) throw new Error("Аудиопоток не найден");
    tr.stream_url = res.stream_url;
    tr.resolved_source = res.resolved_source || tr.source;
    return tr.stream_url;
  }

  function normPathKey(p) {
    let s = String(p || "").trim();
    if (s.startsWith("\\\\?\\UNC\\")) s = "\\\\" + s.slice(8);
    else if (s.startsWith("\\\\?\\")) s = s.slice(4);
    return s.replace(/\//g, "\\").toLowerCase();
  }

  function isSameTrackIdentity(a, b) {
    if (!a || !b) return false;
    if (a.file_identity && b.file_identity && a.file_identity !== b.file_identity) return false;
    if (a.path || b.path) return Boolean(a.path && b.path && normPathKey(a.path) === normPathKey(b.path));
    if (a.url || b.url) return Boolean(a.url && b.url && a.url === b.url);
    if (a.id || b.id) return Boolean(a.id && b.id && a.id === b.id);
    return a.title === b.title && a.artist === b.artist;
  }

  function applyDeckSrcPreservingState(deck, nextUrl) {
    if (!deck || !nextUrl) return;
    const prevTime = Number(deck.currentTime || 0);
    const prevRate = Number(deck.playbackRate || 1);
    const wasPaused = Boolean(deck.paused);
    const restore = () => {
      try {
        deck.playbackRate = prevRate;
        if (prevTime > 0 && Number.isFinite(prevTime)) deck.currentTime = prevTime;
      } catch (_) {}
      if (!wasPaused) {
        deck.play().catch(() => {});
      }
    };
    deck.addEventListener("loadedmetadata", restore, { once: true });
    deck.src = nextUrl;
    syncSmtcNow(!wasPaused);
  }

  async function startCrossfadeToIndex(nextIdx, fadeSec) {
    if (nextIdx < 0 || nextIdx >= musicQueue.length || nextIdx === musicIdx) return;
    const tr = musicQueue[nextIdx];
    const outgoing = curAudio();
    const incoming = altAudio();
    if (!incoming) return;
    const mySeq = ++crossfadeReqSeq;
    let srcUrl;
    try {
      srcUrl = await resolveTrackStreamUrl(tr);
    } catch (_) {
      return;
    }
    if (mySeq !== crossfadeReqSeq || nextIdx >= musicQueue.length || !isSameTrackIdentity(musicQueue[nextIdx], tr) || outgoing?.paused) return;

    ensureAudioGraph();
    if (audioCtx && audioCtx.state === "suspended") {
      audioCtx.resume().catch(() => {});
    }

    crossfadeTargetVol = Number(el("mp-vol")?.value ?? 0.9);
    incoming.src = srcUrl;
    incoming.playbackRate = Number(el("mp-speed")?.value || 1);
    incoming.volume = crossfadeTargetVol <= 0 ? 0 : 0.01;
    try {
      await incoming.play();
    } catch (_) {
      try {
        incoming.pause();
        incoming.removeAttribute("src");
        incoming.load();
      } catch (_2) {}
      return;
    }
    if (mySeq !== crossfadeReqSeq || nextIdx >= musicQueue.length || !isSameTrackIdentity(musicQueue[nextIdx], tr) || outgoing?.paused) {
      try {
        incoming.pause();
        incoming.removeAttribute("src");
        incoming.load();
      } catch (_2) {}
      return;
    }

    playReqSeq += 1;
    musicHistory.push(musicIdx);
    if (musicHistory.length > 100) musicHistory.shift();
    musicIdx = nextIdx;
    if (pendingShuffleCycleReset) {
      shufflePlayedIndices.clear();
      pendingShuffleCycleReset = false;
    }
    shufflePlayedIndices.add(nextIdx);
    pendingShuffledNextIdx = -1;
    if (tr.id) potokHistoryKeys.add(String(tr.id));
    const tkXfade = trackKeyForDedupe(tr);
    if (tkXfade) potokHistoryKeys.add(tkXfade);
    crossfadeArmedForIdx = -1;
    gaplessPreloadedForIdx = -1;
    wavePrefetchedForIdx = -1;
    currentTrackStatSentKey = "";
    currentTrackStatSeconds = 0;

    activeDeck = 1 - activeDeck;
    applyLoadedTrackUi(tr);
    el("mp-artist").textContent = `${tr.artist || "—"} · ${String(tr.resolved_source || tr.source || "LOCAL").toUpperCase()}`;
    startVisualizerLoop();

    if (crossfadeTimer) clearInterval(crossfadeTimer);
    const totalMs = Math.max(500, Math.round(fadeSec * 1000));
    const startedAt = Date.now();
    const outStartVol = outgoing ? outgoing.volume : crossfadeTargetVol;
    crossfadeTimer = setInterval(() => {
      const t = Math.min(1, (Date.now() - startedAt) / totalMs);
      const tv = crossfadeTargetVol;
      const inGain = Math.sin((t * Math.PI) / 2);
      const outGain = Math.cos((t * Math.PI) / 2);
      if (incoming === curAudio()) {
        incoming.volume = tv <= 0 ? 0 : Math.max(0.001, Math.min(1, tv * inGain));
      }
      if (outgoing && outgoing !== curAudio()) {
        outgoing.volume = Math.max(0, outStartVol * outGain);
      }
      if (t >= 1) {
        stopCrossfadeTransition();
      }
    }, 45);

    syncSmtcNow(true);
    if (!el("lyrics-backdrop").classList.contains("hidden") && !lyricsEditMode) {
      void openLyricsForTrack(tr, false);
    }
    renderMusicSearch(state);
    renderMusicLibrary(state);
  }

  async function playMusicTrackAt(idx, customQueue = null, recordHistory = true) {
    if (customQueue) {
      musicQueue = customQueue;
      musicHistory = [];
      shufflePlayedIndices.clear();
      pendingShuffledNextIdx = -1;
      pendingShuffleCycleReset = false;
      waveReqId += 1;
      waveInFlightPromise = null;
    }
    if (idx < 0 || idx >= musicQueue.length) return;
    if (recordHistory && !customQueue && musicIdx >= 0 && musicIdx !== idx) {
      musicHistory.push(musicIdx);
      if (musicHistory.length > 100) musicHistory.shift();
    }
    musicSeekDragging = false;
    stopCrossfadeTransition();
    crossfadeArmedForIdx = -1;
    wavePrefetchedForIdx = -1;
    gaplessPreloadedForIdx = -1;
    musicIdx = idx;
    shufflePlayedIndices.add(idx);
    pendingShuffledNextIdx = -1;
    const mySeq = ++playReqSeq;
    const tr = musicQueue[idx];
    if (tr.id) potokHistoryKeys.add(String(tr.id));
    const tk = trackKeyForDedupe(tr);
    if (tk) potokHistoryKeys.add(tk);
    currentTrackStatSentKey = "";
    currentTrackStatSeconds = 0;

    applyLoadedTrackUi(tr);
    ensureAudioGraph();
    if (audioCtx && audioCtx.state === "suspended") {
      audioCtx.resume().catch(() => {});
    }

    const aud = curAudio();
    aud.pause();
    aud.removeAttribute("src");
    aud.load();

    let srcUrl = tr.stream_url;
    if (!srcUrl) {
      el("mp-artist").textContent = "Подключение аудиопотока...";
      try {
        srcUrl = await resolveTrackStreamUrl(tr);
        if (mySeq !== playReqSeq) return;
        el("mp-artist").textContent = `${tr.artist || "—"} · ${String(tr.resolved_source || tr.source).toUpperCase()}`;
      } catch (e) {
        if (mySeq !== playReqSeq) return;
        el("mp-artist").textContent = `Ошибка: ${e}`;
        showToast(String(e), "error");
        return;
      }
    }

    if (mySeq !== playReqSeq) return;
    aud.src = srcUrl;
    aud.volume = Number(el("mp-vol").value || 0.9);
    aud.playbackRate = Number(el("mp-speed").value || 1);
    syncSmtcNow(true);
    if (!el("lyrics-backdrop").classList.contains("hidden") && !lyricsEditMode) {
      void openLyricsForTrack(tr, false);
    }
    aud.play()
      .then(() => startVisualizerLoop())
      .catch((e) => {
        if (mySeq === playReqSeq) showToast(`Ошибка воспроизведения: ${e}`, "error");
      });
    renderMusicSearch(state);
    renderMusicLibrary(state);
  }

  function syncSmtcNow(isPlaying) {
    const tr = musicQueue[musicIdx];
    const aud = curAudio();
    const hasMedia = Boolean(tr && aud);
    const durMs = hasMedia && Number.isFinite(aud.duration) ? Math.round(aud.duration * 1000) : Math.round((tr?.duration_seconds || 0) * 1000);
    const posMs = hasMedia && Number.isFinite(aud.currentTime) ? Math.round(aud.currentTime * 1000) : 0;
    invoke("update_now_playing_smtc", {
      title: tr?.title || "",
      artist: tr?.artist || "",
      album: tr?.album || "",
      coverUrl: tr?.cover_url || tr?.thumbnail_url || null,
      isPlaying: Boolean(isPlaying),
      hasMedia,
      positionMs: posMs,
      durationMs: durMs,
    }).catch(() => {});
  }

  function isSameLyricsTrack(curTr, lrcTr) {
    return isSameTrackIdentity(curTr, lrcTr);
  }

  function updateSyncedLyricHighlight(curSec) {
    if (!lyricsData || !lyricsData.synced || !lyricsData.lines || !lyricsData.lines.length) return;
    if (el("lyrics-backdrop").classList.contains("hidden")) return;
    const curTr = musicQueue[musicIdx];
    if (!isSameLyricsTrack(curTr, lyricsTrack)) return;

    const curMs = Math.max(0, Math.round(curSec * 1000));
    const lines = lyricsData.lines;
    let found = -1;
    for (let i = 0; i < lines.length; i++) {
      if (lines[i].time_ms <= curMs) found = i;
      else break;
    }
    if (found === activeLyricIdx) return;
    activeLyricIdx = found;

      const container = el("lyrics-body");
      container.querySelectorAll(".lyric-line").forEach((node) => {
        const i = Number(node.dataset.lrcIdx);
        node.classList.toggle("active", i === found);
        node.classList.toggle("past", found >= 0 && i < found);
        if (i === found) {
          node.scrollIntoView({ behavior: "smooth", block: "center" });
        }
      });
  }

  function formatLrcTimestamp(sec) {
    const safe = Math.max(0, Number.isFinite(sec) ? sec : 0);
    const m = Math.floor(safe / 60);
    const s = Math.floor(safe % 60);
    const cs = Math.floor((safe * 100) % 100);
    return `[${String(m).padStart(2, "0")}:${String(s).padStart(2, "0")}.${String(cs).padStart(2, "0")}]`;
  }

  function refreshLyricsEditorActivePreview() {
    const ta = el("lyrics-editor-textarea");
    const lbl = el("lyrics-editor-active-line");
    if (!ta || !lbl) return;
    const lines = ta.value.split(/\r?\n/);
    let viewIdx = Math.max(0, lrcSyncLineIdx);
    while (viewIdx < lines.length && !lines[viewIdx].trim()) viewIdx++;
    const active = viewIdx < lines.length ? lines[viewIdx].trim() : "";
    if (active) {
      lrcSyncLineIdx = viewIdx;
      lbl.innerHTML = `Следующая строка для тайминга (<strong>#${viewIdx + 1}</strong>): <code>${esc(active)}</code>`;
    } else {
      lrcSyncLineIdx = lines.length;
      lbl.innerHTML = "Конец текста (добавьте строки или нажмите 💾 Сохранить .lrc)";
    }
  }

  function setLyricsEditorMode(enabled) {
    lyricsEditMode = Boolean(enabled);
    el("lyrics-body").classList.toggle("hidden", lyricsEditMode);
    el("lyrics-editor-pane").classList.toggle("hidden", !lyricsEditMode);
    el("btn-lyrics-edit-toggle").textContent = lyricsEditMode ? "🎤 Просмотр" : "✎ Редактор .lrc";
    el("btn-lyrics-save").classList.toggle("hidden", !lyricsEditMode && !(lyricsTrack && lyricsTrack.path));
    if (lyricsEditMode && !lyricsDraftDirty) {
      const initial = (lyricsData && (lyricsData.raw_lrc || lyricsData.plain_text)) || "";
      el("lyrics-editor-textarea").value = initial;
      lrcSyncLineIdx = 0;
      const aud = curAudio();
      el("lyrics-sync-curtime").textContent = formatLrcTimestamp(aud ? aud.currentTime : 0).slice(1, -1);
      refreshLyricsEditorActivePreview();
    }
  }

  function renderLyricsHeader(tr) {
    el("lyrics-cover").src = tr.cover_url || tr.thumbnail_url || FALLBACK_AVATAR;
    el("lyrics-title").textContent = tr.title || "Текст песни";
    el("lyrics-sub").textContent = [tr.artist, tr.album].filter(Boolean).join(" · ") || "—";
  }

  async function openLyricsForTrack(tr, forceRefresh = false, keepEditing = false) {
    if (!tr) {
      showToast("Сначала выберите трек", "info");
      return;
    }
    rememberDraft();
    const draft = lyricsDrafts.get(draftKey(tr));
    const myLyricsSeq = ++lyricsReqSeq;
    lyricsTrack = tr;
    lyricsDetached = false;
    lyricsDraftDirty = false;
    lyricsForceRefresh = forceRefresh;
    lyricsData = null;
    activeLyricIdx = -1;
    if (draft !== undefined) {
      lyricsDraftDirty = true;
      el("lyrics-editor-textarea").value = draft;
      lrcSyncLineIdx = 0;
      refreshLyricsEditorActivePreview();
    }
    setLyricsEditorMode(keepEditing || draft !== undefined);
    renderLyricsHeader(tr);
    el("btn-lyrics-save").disabled = false;
    el("btn-lyrics-refresh").disabled = false;
    el("lyrics-status-badge").textContent = "Поиск LRCLIB...";
    el("btn-lyrics-save").classList.toggle("hidden", !lyricsEditMode && !lyricsDraftDirty);
    el("lyrics-body").innerHTML = `<div class="empty-state">Загружаем синхронизированный текст...</div>`;
    el("lyrics-backdrop").classList.remove("hidden");

    try {
      const res = await invoke("fetch_track_lyrics", {
        title: tr.title || "",
        artist: tr.artist || "",
        album: tr.album || "",
        durationSeconds: Number(tr.duration_seconds || 0),
        filePath: tr.path || null,
        expectedIdentity: tr.file_identity || null,
        saveToFile: Boolean(tr.path),
        forceRefresh: Boolean(forceRefresh),
      });
      if (myLyricsSeq !== lyricsReqSeq || !isSameLyricsTrack(lyricsTrack, tr) || el("lyrics-backdrop").classList.contains("hidden")) return;
      lyricsData = res;
      if (lyricsEditMode) {
        const ta = el("lyrics-editor-textarea");
        if (ta && !lyricsDraftDirty && !ta.value.trim()) {
          ta.value = res.raw_lrc || res.plain_text || "";
          lrcSyncLineIdx = 0;
        }
        refreshLyricsEditorActivePreview();
      }
      el("lyrics-status-badge").textContent = res.source === "local"
        ? (res.synced ? "Локальный .lrc (синхр.)" : "Локальный текст")
        : (res.synced ? "LRCLIB · Синхронизирован" : "LRCLIB · Обычный текст");
      el("btn-lyrics-save").classList.toggle("hidden", !lyricsEditMode && !tr.path);

      if (!res.lines || !res.lines.length) {
        el("lyrics-body").innerHTML = `<div class="empty-state">${esc(res.plain_text || "Текст не найден — откройте «✎ Редактор .lrc» чтобы вставить текст и проставить тайминги.")}</div>`;
        return;
      }
      el("lyrics-body").innerHTML = res.lines
        .map((ln, idx) => {
          const text = ln.text && ln.text.trim() ? ln.text : "♪";
          if (res.synced) {
            return `<div class="lyric-line" data-lrc-idx="${idx}" data-lrc-ms="${ln.time_ms}">${esc(text)}</div>`;
          }
          return `<div class="lyric-line plain">${esc(text)}</div>`;
        })
        .join("");

      const aud = curAudio();
      if (aud && res.synced) updateSyncedLyricHighlight(aud.currentTime || 0);
    } catch (e) {
      if (myLyricsSeq !== lyricsReqSeq || !isSameLyricsTrack(lyricsTrack, tr) || el("lyrics-backdrop").classList.contains("hidden")) return;
      lyricsData = { raw_lrc: "", plain_text: "", lines: [], synced: false };
      el("btn-lyrics-save").disabled = false;
      el("btn-lyrics-save").classList.toggle("hidden", !lyricsEditMode && !lyricsDraftDirty);
      el("lyrics-status-badge").textContent = (lyricsEditMode || lyricsDraftDirty) ? "Локальный черновик" : "Не найден";
      el("lyrics-body").innerHTML = `<div class="empty-state">${esc(String(e))}<br/>Нажмите «✎ Редактор .lrc» чтобы создать файл вручную.</div>`;
    }
  }

  function updateMiniFavIcon() {
    const tr = musicQueue[musicIdx];
    const favNorm = new Set(((state && state.config && state.config.music_favorites) || []).map(normPathKey));
    const isFav = Boolean(
      tr &&
        state &&
        state.config &&
        ((tr.path && favNorm.has(normPathKey(tr.path))) ||
          (tr.url && (state.config.online_favorites || []).some((x) => x.url === tr.url)))
    );
    const btn = el("mp-fav");
    btn.textContent = isFav ? "★" : "☆";
    btn.classList.toggle("active", isFav);
    btn.disabled = !(tr && (tr.path || tr.url));
  }

  function resetMiniPlayerUi() {
    el("mp-cover").src = FALLBACK_AVATAR;
    el("mp-title").textContent = "Ничего не выбрано";
    el("mp-artist").textContent = "—";
    el("mp-seek").value = "0";
    el("mp-cur-time").textContent = "0:00";
    el("mp-dur-time").textContent = "0:00";
    el("mp-play").textContent = "▶";
    updateMiniFavIcon();
    updateMiniTransportState();
  }

  function restartCurrentTrack() {
    playReqSeq += 1;
    stopCrossfadeTransition();
    crossfadeArmedForIdx = -1;
    currentTrackStatSentKey = "";
    currentTrackStatSeconds = 0;
    wavePrefetchedForIdx = -1;
    gaplessPreloadedForIdx = -1;
    const aud = curAudio();
    ensureAudioGraph();
    if (audioCtx && audioCtx.state === "suspended") {
      audioCtx.resume().catch(() => {});
    }
    if (!aud.src && musicIdx >= 0) {
      playMusicTrackAt(musicIdx, null, false);
      return;
    }
    aud.currentTime = 0;
    aud.play().catch(() => playMusicTrackAt(musicIdx, null, false));
  }

  function pickNextQueueIdx(opts = {}) {
    const ignoreRepeatOne = Boolean(opts.ignoreRepeatOne);
    const peek = Boolean(opts.peek);
    if (!musicQueue.length) return -1;
    if (musicRepeat === "one" && !ignoreRepeatOne) return musicIdx;
    if (musicShuffle && musicQueue.length > 1) {
      if (
        pendingShuffledNextIdx >= 0 &&
        pendingShuffledNextIdx < musicQueue.length &&
        pendingShuffledNextIdx !== musicIdx
      ) {
        const chosen = pendingShuffledNextIdx;
        if (!peek) {
          pendingShuffledNextIdx = -1;
          if (pendingShuffleCycleReset) {
            shufflePlayedIndices.clear();
            pendingShuffleCycleReset = false;
            if (musicIdx >= 0) shufflePlayedIndices.add(musicIdx);
          }
        }
        return chosen;
      }
      const unplayed = [];
      for (let i = 0; i < musicQueue.length; i++) {
        if (i !== musicIdx && !shufflePlayedIndices.has(i)) unplayed.push(i);
      }
      if (unplayed.length > 0) {
        const chosen = unplayed[Math.floor(Math.random() * unplayed.length)];
        if (peek) {
          pendingShuffledNextIdx = chosen;
          pendingShuffleCycleReset = false;
        } else {
          pendingShuffledNextIdx = -1;
          pendingShuffleCycleReset = false;
        }
        return chosen;
      }
      if (musicRepeat === "off") {
        return -1;
      }
      let next = Math.floor(Math.random() * (musicQueue.length - 1));
      if (next >= musicIdx) next += 1;
      if (peek) {
        pendingShuffledNextIdx = next;
        pendingShuffleCycleReset = true;
      } else {
        pendingShuffledNextIdx = -1;
        pendingShuffleCycleReset = false;
        shufflePlayedIndices.clear();
        if (musicIdx >= 0) shufflePlayedIndices.add(musicIdx);
      }
      return next;
    }
    if (musicIdx + 1 < musicQueue.length) return musicIdx + 1;
    if (musicRepeat === "all") return 0;
    return -1;
  }

  async function playNextMusic(auto = false) {
    if (!musicQueue.length) return;
    if (musicRepeat === "one" && (auto || musicQueue.length === 1)) {
      restartCurrentTrack();
      return;
    }
    const nextIdx = pickNextQueueIdx({ ignoreRepeatOne: !auto, peek: false });
    if (nextIdx >= 0 && !(musicQueue.length === 1 && nextIdx === musicIdx)) {
      void playMusicTrackAt(nextIdx);
      return;
    }
    if (musicQueue.length === 1 && musicRepeat === "all") {
      restartCurrentTrack();
      return;
    }
    if (isWaveEnabled()) {
      const mySeq = playReqSeq;
      const seed = musicQueue[musicIdx];
      const waveRes = await fetchAndAppendWave(seed, true, false);
      if (mySeq !== playReqSeq) return;
      if (waveRes && waveRes.added > 0 && waveRes.firstAddedIdx >= 0 && waveRes.firstAddedIdx < musicQueue.length) {
        void playMusicTrackAt(waveRes.firstAddedIdx);
        return;
      }
    }
    if (!auto && musicQueue.length > 0) {
      shufflePlayedIndices.clear();
      void playMusicTrackAt(0);
    }
  }

  function playPrevMusic() {
    if (!musicQueue.length) return;
    const aud = curAudio();
    if (aud.currentTime > 3 || musicQueue.length === 1) {
      restartCurrentTrack();
      return;
    }
    if (musicHistory.length) {
      const prev = musicHistory.pop();
      if (prev >= 0 && prev < musicQueue.length) {
        playMusicTrackAt(prev, null, false);
        return;
      }
    }
    const prev = musicIdx - 1 >= 0 ? musicIdx - 1 : musicQueue.length - 1;
    playMusicTrackAt(prev, null, false);
  }

  // ── Render Functions ───────────────────────────────────────────────────

  function reconcileLocalQueueWithLibrary(musicLib, movedPathsMap = null, movedRecords = null) {
    if (!Array.isArray(musicLib)) return;
    if (!musicQueue.length && !lyricsTrack && !currentEditTrackPath && !currentPlPickTrackPath) {
      prevMusicLibCount = musicLib.length;
      return;
    }
    const movedMapNorm = new Map();
    if (movedPathsMap && typeof movedPathsMap === "object") {
      for (const [k, v] of Object.entries(movedPathsMap)) {
        if (k && v && typeof v === "string") movedMapNorm.set(normPathKey(k), v);
      }
    }
    const verifiedMovesByOldPath = new Map();
    if (Array.isArray(movedRecords)) {
      for (const rec of movedRecords) {
        if (!rec || !rec.old_path || !rec.new_path) continue;
        const ok = normPathKey(rec.old_path);
        let list = verifiedMovesByOldPath.get(ok);
        if (!list) { list = []; verifiedMovesByOldPath.set(ok, list); }
        list.push(rec);
      }
    }
    const byPath = new Map();
    for (const item of musicLib) {
      if (item.path) byPath.set(normPathKey(item.path), item);
    }
    // Never substitute across hardlinks (same file_identity, different paths) and never follow stale move records.
    const resolveLocal = (tr) => {
      if (!tr?.path) return null;
      const key = normPathKey(tr.path);
      const trId = tr.file_identity || null;
      const recs = verifiedMovesByOldPath.get(key);
      if (recs) {
        for (const rec of recs) {
          const recOldId = rec.old_identity || null;
          if (recOldId !== trId) continue;
          const destItem = byPath.get(normPathKey(rec.new_path));
          if (!destItem) continue;
          const recNewId = rec.new_identity || null;
          const destId = destItem.file_identity || null;
          if (recNewId) {
            if (destId === recNewId) return destItem;
          } else if (trId && destId === trId) {
            return destItem;
          }
        }
      }
      const direct = byPath.get(key);
      const moved = byPath.get(normPathKey(movedMapNorm.get(key)));
      if (trId) {
        if (moved?.file_identity === trId) return moved;
        if (direct?.file_identity === trId) return direct;
        return null;
      }
      if (direct && tr.id && direct.id && tr.id !== direct.id) return moved || null;
      return direct || moved || null;
    };
    if (currentEditTrackPath) {
      const resolvedEdit = resolveLocal({ path: currentEditTrackPath, file_identity: currentEditIdentity });
      currentEditTrackPath = resolvedEdit?.path || null;
      currentEditIdentity = resolvedEdit ? (resolvedEdit.file_identity ?? currentEditIdentity) : null;
    }
    if (currentPlPickTrackPath) {
      const resolvedPick = resolveLocal({ path: currentPlPickTrackPath, file_identity: currentPickIdentity });
      currentPlPickTrackPath = resolvedPick?.path || null;
      currentPickIdentity = resolvedPick ? (resolvedPick.file_identity ?? currentPickIdentity) : null;
    }
    const trackFieldsDiffer = (tr, matched) => (
      tr.id !== matched.id ||
      tr.path !== matched.path ||
      tr.file_identity !== matched.file_identity ||
      tr.filename !== matched.filename ||
      tr.title !== matched.title ||
      tr.artist !== matched.artist ||
      tr.album !== matched.album ||
      tr.format !== matched.format ||
      tr.size_bytes !== matched.size_bytes ||
      tr.modified_epoch !== matched.modified_epoch ||
      tr.duration_seconds !== matched.duration_seconds ||
      tr.duration_label !== matched.duration_label ||
      tr.stream_url !== matched.stream_url ||
      tr.cover_url !== matched.cover_url ||
      tr.has_lrc !== matched.has_lrc ||
      tr.lrc_path !== matched.lrc_path ||
      tr.genre !== matched.genre ||
      tr.year !== matched.year ||
      tr.track_number !== matched.track_number
    );
    const canPruneDeleted = prevMusicLibCount > 0 || musicLib.length > 0;
    const prevActiveTrack = musicIdx >= 0 ? musicQueue[musicIdx] : null;
    const prevActiveStreamUrl = prevActiveTrack?.stream_url || "";
    const nextQueue = [];
    const oldToNewIdx = new Map();
    let nextActiveIdx = -1;
    let activeChanged = false;
    let activeStreamChanged = false;
    let anyEntryChanged = false;
    for (let i = 0; i < musicQueue.length; i++) {
      const tr = musicQueue[i];
      if (!tr.is_local && !tr.path) {
        if (i === musicIdx) nextActiveIdx = nextQueue.length;
        oldToNewIdx.set(i, nextQueue.length);
        nextQueue.push(tr);
        continue;
      }
      const matched = resolveLocal(tr);
      if (matched) {
        const changed = trackFieldsDiffer(tr, matched);
        if (changed) migrateDraftKey(tr, matched);
        const updated = changed
          ? {
              ...tr,
              id: matched.id,
              path: matched.path,
              file_identity: matched.file_identity,
              filename: matched.filename,
              title: matched.title,
              artist: matched.artist,
              album: matched.album,
              format: matched.format,
              size_bytes: matched.size_bytes,
              modified_epoch: matched.modified_epoch,
              duration_seconds: matched.duration_seconds,
              duration_label: matched.duration_label,
              stream_url: matched.stream_url,
              cover_url: matched.cover_url,
              has_lrc: matched.has_lrc,
              lrc_path: matched.lrc_path,
              genre: matched.genre,
              year: matched.year,
              track_number: matched.track_number,
            }
          : tr;
        if (changed) anyEntryChanged = true;
        if (i === musicIdx) {
          nextActiveIdx = nextQueue.length;
          if (
            tr.path !== updated.path ||
            tr.title !== updated.title ||
            tr.artist !== updated.artist ||
            tr.cover_url !== updated.cover_url ||
            tr.stream_url !== updated.stream_url
          ) {
            activeChanged = true;
          }
          if (prevActiveStreamUrl && updated.stream_url && prevActiveStreamUrl !== updated.stream_url) {
            activeStreamChanged = true;
          }
        }
        oldToNewIdx.set(i, nextQueue.length);
        nextQueue.push(updated);
      } else if (!canPruneDeleted) {
        if (i === musicIdx) nextActiveIdx = nextQueue.length;
        oldToNewIdx.set(i, nextQueue.length);
        nextQueue.push(tr);
      } else {
        anyEntryChanged = true;
      }
    }
    const queueShrank = nextQueue.length !== musicQueue.length;
    if (queueShrank) {
      if (Array.isArray(musicHistory)) {
        musicHistory = musicHistory
          .filter((oldIdx) => oldToNewIdx.has(oldIdx))
          .map((oldIdx) => oldToNewIdx.get(oldIdx));
      }
      if (shufflePlayedIndices && typeof shufflePlayedIndices.clear === "function") {
        const remapped = new Set();
        for (const oldIdx of shufflePlayedIndices) {
          if (oldToNewIdx.has(oldIdx)) remapped.add(oldToNewIdx.get(oldIdx));
        }
        shufflePlayedIndices = remapped;
      }
      pendingShuffledNextIdx = -1;
      pendingShuffleCycleReset = false;
      crossfadeArmedForIdx = -1;
      wavePrefetchedForIdx = -1;
      gaplessPreloadedForIdx = -1;
      crossfadeReqSeq += 1;
    }
    if (queueShrank || activeChanged) {
      musicQueue = nextQueue;
      if (musicQueue.length === 0) {
        playReqSeq += 1;
        stopCrossfadeTransition();
        const aud = curAudio();
        if (aud) {
          aud.pause();
          aud.removeAttribute("src");
          aud.load();
        }
        musicIdx = -1;
        resetMiniPlayerUi();
        if (typeof syncSmtcNow === "function") syncSmtcNow(false);
      } else if (nextActiveIdx >= 0) {
        musicIdx = nextActiveIdx;
        if (activeChanged) {
          const cur = musicQueue[musicIdx];
          el("mp-cover").src = cur.cover_url || cur.thumbnail_url || FALLBACK_AVATAR;
          el("mp-title").textContent = cur.title || "Без названия";
          el("mp-artist").textContent = `${cur.artist || "—"} · ${String(cur.resolved_source || cur.source || "LOCAL").toUpperCase()}`;
          if (activeStreamChanged) {
            const aud = curAudio();
            if (aud && aud.src && typeof applyDeckSrcPreservingState === "function") {
              applyDeckSrcPreservingState(aud, cur.stream_url);
            }
          }
        }
      } else if (prevActiveTrack) {
        musicIdx = Math.min(musicIdx, musicQueue.length - 1);
        void playMusicTrackAt(musicIdx, null, false);
      }
    } else if (anyEntryChanged) {
      musicQueue = nextQueue;
    }
    if (lyricsTrack?.path && !lyricsDetached && !el("lyrics-backdrop").classList.contains("hidden")) {
      const match = resolveLocal(lyricsTrack);
      const changedFile = match && ((lyricsTrack.size_bytes && match.size_bytes && lyricsTrack.size_bytes !== match.size_bytes) ||
        (isSameLyricsTrack(lyricsTrack, match) && lyricsTrack.modified_epoch && match.modified_epoch &&
          lyricsTrack.modified_epoch !== match.modified_epoch));
      if (!match || changedFile) {
        ++lyricsReqSeq;
        lyricsDetached = true;
        el("lyrics-status-badge").textContent = "Трек изменён или недоступен";
        el("btn-lyrics-save").disabled = true;
        el("btn-lyrics-refresh").disabled = true;
        if (!lyricsData) el("lyrics-body").textContent = "Файл недоступен. Черновик можно скопировать из редактора.";
      } else if (trackFieldsDiffer(lyricsTrack, match)) {
        const moved = normPathKey(lyricsTrack.path) !== normPathKey(match.path)
          || lyricsTrack.file_identity !== match.file_identity;
        migrateDraftKey(lyricsTrack, match);
        lyricsTrack = { ...lyricsTrack, ...match };
        if (lyricsDraftDirty && draftKey(lyricsTrack)) {
          lyricsDrafts.set(draftKey(lyricsTrack), el("lyrics-editor-textarea").value);
        }
        renderLyricsHeader(lyricsTrack);
        if (moved && !lyricsData) {
          if (lyricsDraftDirty || (lyricsEditMode && el("lyrics-editor-textarea").value)) {
            ++lyricsReqSeq;
            el("lyrics-status-badge").textContent = "Черновик";
            el("lyrics-body").textContent = "Трек перемещён. Черновик сохранён в редакторе.";
          } else {
            void openLyricsForTrack(lyricsTrack, lyricsForceRefresh, lyricsEditMode);
          }
        }
      }
    }
    prevMusicLibCount = musicLib.length;
  }

  function applyState(s) {
    if (!s || typeof s !== "object" || !s.config || (lastVersion && s.version < lastVersion)) return false;
    const prevVersion = lastVersion;
    try {
    state = s;
    const firstLoad = lastVersion === 0;
    lastVersion = s.version;

    const cfg = s.config || {};
    if (el("settings-backdrop").classList.contains("hidden")) {
      applyTheme(cfg.theme || "nothing-os");
    }
    const eqSig = JSON.stringify([cfg.eq_preset || "normal", cfg.eq_bands || [], cfg.music_volume ?? 0.9]);
    if ((firstLoad || eqSig !== lastSyncedEqSig) && cfg.eq_bands && cfg.eq_bands.length === 10) {
      lastSyncedEqSig = eqSig;
      eqBands = [...cfg.eq_bands];
      eqPreset = cfg.eq_preset || "normal";
      const v = cfg.music_volume ?? 0.9;
      el("mp-vol").value = String(v);
      crossfadeTargetVol = Number(v);
      if (!crossfadeTimer) {
        const ca = curAudio();
        if (ca) ca.volume = crossfadeTargetVol;
        const aa = altAudio();
        if (aa) aa.volume = crossfadeTargetVol;
      }
      if (audioGraphReady && typeof applyEqGains === "function") applyEqGains();
      if (!el("eq-backdrop").classList.contains("hidden") && typeof renderEqModal === "function") renderEqModal();
    }
    reconcileLocalQueueWithLibrary(s.music_library, s.last_moved_paths || null, s.last_moved_records || null);
    if (!el("pl-pick-backdrop").classList.contains("hidden") && typeof renderPlaylistPicker === "function") {
      renderPlaylistPicker();
    }
    updateCompressorSettings();
    el("app-version-pill").textContent = `v${s.app_version} · Rust`;
    el("ota-current-ver").textContent = `Текущая версия: v${s.app_version}`;
    updateSectionUi(cfg.active_section || "video");

    // Top switcher summaries
    const vAud = cfg.video_audio === "original" ? "Оригинал" : cfg.video_audio;
    const vQual = ((cfg.video_formats && cfg.video_formats[0]) || "max");
    const vQualLbl = (VIDEO_QUALS.find(([q]) => q === vQual) || [vQual, vQual])[1];
    el("video-info-line").textContent = `${vQualLbl} .mp4 · Озвучка: ${vAud}${cfg.download_subtitles ? " · Субтитры" : ""}${cfg.sponsorblock_enabled ? " · SponsorBlock" : ""}`;
    el("video-dir-line").textContent = s.resolved_video_dir || "";
    el("video-badge-count").textContent = `${(s.video_library || []).length} видео`;

    const fmtMap = { audio_mp3: "MP3", audio_flac: "FLAC", audio_m4a: "M4A", audio_opus: "OPUS", audio_source: "Исходный" };
    el("music-info-line").textContent = `Формат: ${fmtMap[cfg.default_music_format] || "MP3"} · YT Music, SoundCloud, Spotify`;
    el("music-dir-line").textContent = s.resolved_music_dir || "";
    el("music-badge-count").textContent = `${(s.music_library || []).length} треков`;

    // Header pills
    el("pill-proxy").textContent = `Прокси: ${cfg.proxy || "auto"}`;
    const cLabel = cfg.cookies_file ? "Cookies: файл" : cfg.cookies_browser !== "none" ? `Cookies: ${cfg.cookies_browser}` : "Cookies: без";
    el("pill-cookies").textContent = cLabel;
    el("pill-js").textContent = s.dependencies && s.dependencies.js_runtime ? `JS: ${s.dependencies.js_runtime}` : "JS: нет";

    const dep = el("dep-banner");
    const depsBroken = Boolean(s.dependencies && !s.dependencies.ok);
    if (depsBroken) {
      dep.textContent = s.dependencies.bundle_error || "Не найдены yt-dlp или ffmpeg — проверьте папку %LOCALAPPDATA%\\YT Downloader\\bin или перезапустите приложение.";
      dep.classList.remove("hidden");
    } else {
      dep.classList.add("hidden");
    }
    for (const depBtnId of [
      "btn-download",
      "btn-search-go",
      "btn-msearch-go",
      "btn-update-ytdlp",
      "btn-launch-potok",
      "btn-prompt-confirm",
      "btn-probe-confirm",
    ]) {
      const b = el(depBtnId);
      if (b) b.disabled = depsBroken;
    }

    // Preview strip
    const ps = el("preview-strip");
    const pt = el("preview-text");
    if (s.preview && s.preview.loading) {
      ps.dataset.state = "loading";
      pt.textContent = "Проверяем доступные форматы и дорожки...";
    } else if (s.preview && s.preview.metadata) {
      const m = s.preview.metadata;
      ps.dataset.state = "loaded";
      pt.textContent = `${m.title}${m.duration_str ? " (" + m.duration_str + ")" : ""}${m.max_height ? " · до " + m.max_height + "p" : ""}${m.has_ru_audio ? " · RU озвучка есть" : ""}`;
    } else if (s.preview && s.preview.error) {
      ps.dataset.state = "error";
      pt.textContent = s.preview.error;
    } else {
      ps.dataset.state = "idle";
      pt.textContent = "Вставьте ссылку — проверим доступные форматы (360p–4K) и озвучки";
    }

    // Overall progress
    el("progress-card").classList.toggle("active", Boolean(s.downloading));
    el("progress-status").textContent = (s.downloading ? "● " : "") + (s.overall_label || "Готов к загрузке");
    el("progress-pct").textContent = `${Math.round(s.overall_percent || 0)}%`;
    el("progress-fill").style.width = `${Math.max(0, Math.min(100, s.overall_percent || 0))}%`;
    const activeVQ = (s.queue || []).filter(
      (q) => (q.status === "pending" || q.status === "downloading") && q.section !== "music"
    ).length;
    const activeMQ = (s.queue || []).filter(
      (q) => (q.status === "pending" || q.status === "downloading") && q.section === "music"
    ).length;
    el("btn-cancel").classList.toggle("hidden", activeVQ === 0);
    el("btn-mcancel").classList.toggle("hidden", activeMQ === 0);

    // Queue badge in Music
    el("music-queue-badge").textContent = String(activeMQ);
    el("music-queue-badge").classList.toggle("hidden", activeMQ === 0);

    // Subs count badge
    const subNewTotal = Object.values((s.subscriptions && s.subscriptions.new_counts) || {}).reduce((a, b) => a + b, 0);
    const subCount = (cfg.subscribed_channels || []).length;
    el("subs-count-badge").textContent = subNewTotal > 0 ? `+${subNewTotal}` : String(subCount);
    el("subs-count-badge").classList.toggle("hidden", subCount === 0);
    el("subs-tab-badge").textContent = `+${subNewTotal}`;
    el("subs-tab-badge").classList.toggle("hidden", subNewTotal === 0);

    renderQueues(s);
    renderHistoryViews(s);
    renderLogs(s);
    renderQuickTags(s);
    renderVideoDiscover();
    renderVideoLibrary(s);
    renderMusicSearch(s);
    renderMusicLibrary(s);
    renderMusicProbeModal(s);
    const watched = s.config.watched_music || [];
    el("btn-sync-music").classList.toggle("hidden",!watched.length);
    el("followed-music").innerHTML=watched.map(w=>'<div class="switch-row"><span>'+esc(w.title)+'</span><button type="button" class="btn btn-mini btn-secondary" data-unwatch="'+esc(w.id)+'">Отключить</button></div>').join("") || "Откройте плейлист по ссылке и включите автозагрузку новых треков.";
    renderPrompt(s);
    renderOnlinePlayer(s);
    renderUpdatesStatus(s);
    renderLanSyncModal(s);
    updateMiniFavIcon();
    updateMiniTransportState();

    if (s.toast && s.toast.id > lastToastId) {
      lastToastId = s.toast.id;
      showToast(s.toast.message, s.toast.severity);
    }
    firstRenderSucceeded = true;
    return true;
    } catch (err) {
      if (!firstRenderSucceeded) lastVersion = prevVersion;
      throw err;
    }
  }

  function renderQueueHtml(items, emptyText) {
    if (!items.length) return `<div class="empty-state">${emptyText}</div>`;
    const failed = items.filter(q => q.status === "error");
    const retry = failed.length ? '<button class="btn btn-secondary btn-mini" data-continue-section="' + esc(failed[0].section) + '">Продолжить незавершённые (' + failed.length + ')</button>' : "";
    const groups = new Map();
    for (const q of failed) if (q.album_group) groups.set(q.album_group,1+(groups.get(q.album_group)||0));
    const perAlbum = [...groups].filter(([,n])=>n<failed.length).map(([name,n])=>
      '<button class="btn btn-ghost btn-mini" data-continue-section="'+esc(failed[0].section)+'" data-continue-album="'+esc(name)+'">'+esc(name)+' · '+n+'</button>').join("");
    return retry + perAlbum + items
      .map((q) => {
        const pct = Math.max(0, Math.min(100, Math.round(q.percent || 0)));
        const cls = q.status === "done" ? "done" : q.status === "error" ? "error" : q.status === "cancelled" ? "cancelled" : q.status === "downloading" ? "downloading" : "";
        return `
          <div class="queue-item" data-qitem-id="${q.item_id}">
            <div class="queue-item-top">
              <div class="queue-item-left">
                <span class="q-badge">${esc(q.source_label)} · ${esc(q.quality.replace("audio_", "").toUpperCase())}</span>
                <span class="q-title" title="${esc(q.title || q.url)}">${esc(q.title || q.url)}</span>
              </div>
              ${q.status === "error" ? '<button class="btn btn-mini btn-secondary" data-continue-section="'+esc(q.section)+'" data-continue-id="'+q.item_id+'">Повторить</button>' : ""}
            <span class="q-status ${cls}">${esc(q.stage_label || q.status)}</span>
            </div>
            <div class="q-mini-bar"><div class="q-mini-bar-fill ${cls}" style="width:${pct}%"></div></div>
            ${q.error ? `<div class="hint-line" style="color:var(--error)">${esc(q.error)}</div>` : ""}
          </div>
        `;
      })
      .join("");
  }

  function renderQueues(s) {
    const all = s.queue || [];
    const vids = all.filter((q) => q.section !== "music");
    const mus = all.filter((q) => q.section === "music");
    el("queue-title").textContent = `Очередь (${vids.length})`;
    el("queue-list").innerHTML = renderQueueHtml(vids, "Очередь видео пуста.");
    el("mqueue-title").textContent = `Очередь музыки (${mus.length})`;
    el("music-queue-list").innerHTML = renderQueueHtml(mus, "Очередь музыки пуста.");
  }

  function renderHistorySection(section, items, filterInputId, listElId) {
    const q = ((el(filterInputId)?.value) || "").trim().toLowerCase();
    let list = (items || []).filter((h) => (section === "music" ? h.section === "music" : h.section !== "music"));
    if (q) {
      list = list.filter(
        (h) =>
          (h.title || "").toLowerCase().includes(q) ||
          (h.artist || "").toLowerCase().includes(q) ||
          (h.quality || "").toLowerCase().includes(q)
      );
    }
    const target = el(listElId);
    if (!target) return;
    if (!list.length) {
      target.innerHTML = `<div class="empty-state">История ${section === "music" ? "музыки" : "видео"} пуста.</div>`;
      return;
    }
    target.innerHTML = list
      .map((h) => {
        const sub = [
          h.artist,
          h.quality.replace("audio_", "").toUpperCase(),
          h.audio && h.audio !== "original" ? h.audio.toUpperCase() : null,
          fmtBytes(h.file_size_bytes),
          h.downloaded_label,
        ]
          .filter(Boolean)
          .join(" · ");
        return `
          <div class="history-item">
            <div class="history-item-meta">
              <div class="q-title" title="${esc(h.title)}">${esc(h.title)}</div>
              <div class="info-secondary">${esc(sub)}</div>
            </div>
            <div class="pane-actions">
              <button class="btn btn-secondary btn-mini" type="button" data-hist-retry="${esc(h.id)}" title="Скачать снова">↻</button>
              <button class="q-icon-btn" type="button" data-hist-del="${esc(h.id)}" title="Удалить из истории">✕</button>
            </div>
          </div>
        `;
      })
      .join("");
  }

  function renderHistoryViews(s) {
    const all = (s && s.download_history) || [];
    const vCount = all.filter((h) => h.section !== "music").length;
    const mCount = all.filter((h) => h.section === "music").length;
    if (el("vhistory-count")) el("vhistory-count").textContent = String(vCount);
    if (el("mhistory-count")) el("mhistory-count").textContent = String(mCount);
    renderHistorySection("video", all, "video-history-filter", "video-history-list");
    renderHistorySection("music", all, "music-history-filter", "music-history-list");
  }

  function switchQueueHistoryTab(section, mode) {
    const isHist = mode === "history";
    if (section === "video") {
      videoQueuePane = mode;
      el("btn-vtab-queue").classList.toggle("active", !isHist);
      el("btn-vtab-history").classList.toggle("active", isHist);
      el("queue-list").classList.toggle("hidden", isHist);
      el("video-history-pane").classList.toggle("hidden", !isHist);
      el("btn-clear-queue").classList.toggle("hidden", isHist);
      el("btn-clear-vhistory").classList.toggle("hidden", !isHist);
    } else {
      musicQueuePane = mode;
      el("btn-mtab-queue").classList.toggle("active", !isHist);
      el("btn-mtab-history").classList.toggle("active", isHist);
      el("music-queue-list").classList.toggle("hidden", isHist);
      el("music-history-pane").classList.toggle("hidden", !isHist);
      el("btn-mclear").classList.toggle("hidden", isHist);
      el("btn-clear-mhistory").classList.toggle("hidden", !isHist);
    }
  }

  function renderLanSyncModal(s) {
    if (el("lan-sync-backdrop").classList.contains("hidden")) return;
    const plSel = el("lan-send-playlist");
    if (plSel && s && s.config) {
      const prev = plSel.value;
      const pls = s.config.music_playlists || [];
      plSel.innerHTML = `<option value="">Вся музыкальная медиатека</option>` + pls.map((p) => `<option value="${esc(p.id)}">Плейлист: ${esc(p.name)} (${(p.track_paths || []).length})</option>`).join("");
      if (prev && pls.some((p) => p.id === prev)) plSel.value = prev;
    }
    const peersWrap = el("lan-saved-peers");
    const peers = (s && s.config && s.config.saved_lan_peers) || [];
    if (peersWrap) {
      if (peers.length) {
        peersWrap.classList.remove("hidden");
        peersWrap.innerHTML = peers
          .map((pr) => {
            const tgt = String(pr.target || (pr.ip ? `http://${pr.ip}:${pr.port || 80}` : "") || "");
            if (!tgt) return "";
            return `<button class="quick-tag" type="button" data-lan-peer-target="${esc(tgt)}" data-lan-peer-pin="${esc(pr.pin || "")}">📱 ${esc(pr.name || tgt)} (${esc(tgt.replace(/^https?:\/\//, ""))})</button>`;
          })
          .join("");
      } else {
        peersWrap.classList.add("hidden");
      }
    }
    const ls = (s && s.lan_sync) || {};
    const body = el("lan-sync-body");
    if (lanSyncStarting) {
      body.innerHTML = `<div class="empty-state">Запуск Wi-Fi раздачи и генерация QR...</div>`;
      return;
    }
    if (!ls.active) {
      body.innerHTML = lanSyncError
        ? `<div class="empty-state" style="color:var(--error)">${esc(lanSyncError)}</div>`
        : `<div class="empty-state">Раздача остановлена. Нажмите «Обновить статус», чтобы запустить заново.</div>`;
      return;
    }
    const altHtml = (ls.alt_urls || []).length
      ? `<div class="muted-note">Запасные адреса: ${(ls.alt_urls || []).map((u) => `<code>${esc(u)}</code>`).join(", ")}</div>`
      : "";
    body.innerHTML = `
      <div class="lan-sync-grid">
        <div class="qr-box">${ls.qr_svg || ""}</div>
        <div style="display:flex;flex-direction:column;gap:8px;min-width:0">
          <div class="info-primary">Откройте <strong>YT Downloader</strong> на телефоне → «Настройки / Медиатека → Перенос с ПК (Wi-Fi)»</div>
          <div class="muted-note">Адрес сервера в локальной сети:</div>
          <div><code>${esc(ls.http_url)}</code></div>
          ${altHtml}
          <div class="muted-note">PIN-код подключения (или отсканируйте QR):</div>
          <div class="pin-badge">${esc(ls.token)}</div>
          <div class="artist-stats-chips">
            <span class="stat-pill">🎵 Треков: ${ls.track_count}</span>
            <span class="stat-pill">📑 Плейлистов: ${ls.playlist_count}</span>
            <span class="stat-pill">🔔 Подписок: ${ls.subscription_count}</span>
            <span class="stat-pill">⬇ Передано файлов: ${ls.transferred_tracks}</span>
          </div>
          ${ls.last_client ? `<div class="muted-note">Последний клиент: ${esc(ls.last_client)}</div>` : ""}
          <div class="hint-line">Телефон и ПК должны быть в одной Wi-Fi сети (в Android-эмуляторе: адрес <code>10.0.2.2:${ls.port}</code>).</div>
        </div>
      </div>
    `;
  }

  function renderLogs(s) {
    const html = (s.logs || [])
      .map((l) => `<div class="log-line ${esc(l.level)}"><span class="log-time">${esc(l.time)}</span><span class="log-msg">${esc(l.text)}</span></div>`)
      .join("");
    for (const id of ["log-view", "music-log-view"]) {
      const box = el(id);
      const atBot = box.scrollHeight - box.scrollTop - box.clientHeight < 30;
      box.innerHTML = html;
      if (atBot) box.scrollTop = box.scrollHeight;
    }
  }

  function renderQuickTags(s) {
    const presets = (s.config && s.config.custom_search_presets) || DEFAULT_TAGS;
    const html =
      presets.map((t) => `<button class="quick-tag" type="button" data-qtag="${esc(t)}"># ${esc(t)}</button>`).join("") +
      `<button class="quick-tag quick-tag-edit" type="button" data-open-tags="1">⚙ Настроить теги</button>`;
    el("quick-tags-strip").innerHTML = html;
    el("music-quick-tags").innerHTML = html;

    el("tags-editor-list").innerHTML = presets.length
      ? presets.map((t) => `<span class="history-chip"><span>${esc(t)}</span><button class="history-chip-del" type="button" data-del-tag="${esc(t)}">✕</button></span>`).join("")
      : `<span class="muted-note">Тегов пока нет — добавьте свой или нажмите «Сбросить».</span>`;
  }

  // ── Video Discover / Authors / Subscriptions / Video Library ────────────

  function renderVideoDiscover() {
    if (!state) return;
    const ch = state.channel || {};
    const search = state.search || {};

    el("channel-profile-view").classList.toggle("hidden", !ch.open);
    el("subscriptions-view").classList.toggle("hidden", ch.open || activeVideoMode !== "subscriptions");
    el("search-results-view").classList.toggle("hidden", ch.open || activeVideoMode === "subscriptions");

    if (ch.open) {
      if (ch.loading) {
        el("channel-profile-view").innerHTML = `<div class="empty-state">Загрузка канала...</div>`;
        return;
      }
      const p = ch.profile;
      if (!p) {
        el("channel-profile-view").innerHTML = `<button id="btn-ch-back" class="btn btn-secondary btn-mini" type="button">← Назад</button><div class="empty-state">${esc(ch.error || "Ошибка")}</div>`;
        return;
      }
      const isSub = (state.config.subscribed_channels || []).some((c) => c.channel_id === p.channel_id);
      const vids = channelTab === "popular" ? ch.popular_videos || [] : p.latest_videos || [];
      el("channel-profile-view").innerHTML = `
        <div class="channel-header-actions">
          <button id="btn-ch-back" class="btn btn-secondary btn-mini" type="button">← Назад</button>
          <div class="spacer"></div>
          <button id="btn-ch-sub" class="btn ${isSub ? "btn-secondary" : "btn-primary"} btn-mini" type="button">${isSub ? "✓ В подписках" : "+ Подписаться"}</button>
        </div>
        <div class="channel-banner-box">
          ${p.banner_url ? `<img class="channel-banner-img" src="${esc(p.banner_url)}" alt="">` : ""}
          <div class="channel-header-body">
            <img class="channel-avatar-lg" src="${esc(p.avatar_url || FALLBACK_AVATAR)}" alt="">
            <div class="channel-header-meta">
              <div class="channel-title-lg">${esc(p.title)} ${p.is_verified ? "✓" : ""}</div>
              <div class="channel-stats-line">${esc([p.handle, p.subscriber_count_text].filter(Boolean).join(" · "))}</div>
              ${p.description ? `<div class="channel-desc-text">${esc(p.description)}</div>` : ""}
            </div>
          </div>
        </div>
        <div class="channel-tabs">
          <button class="mode-chip ${channelTab === "latest" ? "active" : ""}" data-ch-tab="latest" type="button">Новое</button>
          <button class="mode-chip ${channelTab === "popular" ? "active" : ""}" data-ch-tab="popular" type="button">Популярное</button>
        </div>
        ${channelTab === "popular" && ch.popular_loading
          ? `<div class="empty-state">Загружаем популярные видео...</div>`
          : vids.length
            ? `<div class="results-grid">${vids.map(renderVideoCard).join("")}</div>`
            : `<div class="empty-state">Нет доступных видео в этой вкладке.</div>`}
      `;
      return;
    }

    if (activeVideoMode === "subscriptions") {
      const subs = state.config.subscribed_channels || [];
      if (!subs.length) {
        el("subscriptions-view").innerHTML = `<div class="empty-state">У вас пока нет подписок. Откройте любого автора через поиск и нажмите «+ Подписаться».</div>`;
        return;
      }
      const newMap = (state.subscriptions && state.subscriptions.new_counts) || {};
      el("subscriptions-view").innerHTML = `
        ${state.subscriptions.last_summary ? `<div class="hint-line">${esc(state.subscriptions.last_summary)} (${esc(state.subscriptions.last_checked || "")})</div>` : ""}
        <div class="subs-channels-bar">
          ${subs
            .map(
              (c) => `
              <div class="subs-pill">
                <img class="subs-pill-avatar" src="${esc(c.avatar_url || FALLBACK_AVATAR)}" alt="">
                <button class="subs-pill-name" type="button" data-open-sub="${esc(c.channel_id)}">${esc(c.title)} ${newMap[c.channel_id] ? "(+" + newMap[c.channel_id] + ")" : ""}</button>
                <button class="subs-pill-toggle ${c.auto_download ? "on" : ""}" type="button" data-sub-autodl="${esc(c.channel_id)}">${c.auto_download ? "Авто-1080p: ВКЛ" : "Авто-1080p"}</button>
              </div>
            `
            )
            .join("")}
        </div>
      `;
      return;
    }

    const modeMatches = search.mode === activeVideoMode;
    if (search.loading && modeMatches) {
      el("search-results-view").innerHTML = `<div class="empty-state">Ищем на YouTube...</div>`;
      return;
    }
    if (search.error && modeMatches) {
      el("search-results-view").innerHTML = `<div class="empty-state" style="color:var(--warning)">${esc(search.error)}</div>`;
      return;
    }

    const chans = modeMatches ? search.channels || [] : [];
    const vids = (modeMatches && search.mode === "youtube") ? search.videos || [] : [];
    const hasVideoQuery = Boolean((search.query || "").trim()) && modeMatches;
    if (!chans.length && !vids.length) {
      el("search-results-view").innerHTML = hasVideoQuery
        ? '<div class="empty-state">Ничего не найдено.</div>'
        : `<div class="empty-state">${activeVideoMode === "authors" ? "Введите имя или @handle канала выше, чтобы найти авторов YouTube." : "Введите запрос выше и нажмите «Поиск», чтобы найти видео или каналы YouTube."}</div>`;
      return;
    }
    el("search-results-view").innerHTML = `
      ${chans.length ? `<div class="authors-strip">${chans.map((c, i) => `
        <div class="author-card" data-open-chan="${i}">
          <img class="author-avatar" src="${esc(c.avatar_url || FALLBACK_AVATAR)}" alt="">
          <div class="author-info">
            <div class="author-title">${esc(c.title)} ${c.is_verified ? "✓" : ""}</div>
            <div class="author-sub">${esc([c.handle, c.subscriber_count_text].filter(Boolean).join(" · "))}</div>
          </div>
        </div>`).join("")}</div>` : ""}
      ${vids.length ? `<div class="results-grid">${vids.map(renderVideoCard).join("")}</div>` : ""}
    `;
  }

  function renderVideoCard(v) {
    const meta = [v.artist, v.published_ago, v.view_count_text].filter(Boolean).join(" · ");
    return `
      <div class="media-card">
        <div class="media-thumb-wrap" data-vplay="${esc(v.url)}" data-vtitle="${esc(v.title)}" data-vartist="${esc(v.artist)}" data-vthumb="${esc(v.thumbnail_url || "")}">
          <img class="media-thumb" src="${esc(v.thumbnail_url || FALLBACK_AVATAR)}" alt="">
          ${v.duration_label ? `<span class="media-dur">${esc(v.duration_label)}</span>` : ""}
        </div>
        <div class="media-info">
          <div class="media-title" title="${esc(v.title)}">${esc(v.title)}</div>
          <div class="media-meta" title="${esc(meta)}">${esc(meta)}</div>
          <div class="media-actions">
            <button class="btn btn-accent-outline btn-mini" type="button" data-vplay="${esc(v.url)}" data-vtitle="${esc(v.title)}" data-vartist="${esc(v.artist)}" data-vthumb="${esc(v.thumbnail_url || "")}">▶ Смотреть</button>
            <button class="btn btn-primary btn-mini" type="button" data-vdl="${esc(v.url)}">⬇ Скачать</button>
          </div>
        </div>
      </div>
    `;
  }

  function renderVideoLibrary(s) {
    const filter = (el("video-lib-filter").value || "").trim().toLowerCase();
    const list = (s.video_library || []).filter((v) =>
      !filter || v.title.toLowerCase().includes(filter) || v.artist.toLowerCase().includes(filter)
    );
    if (!list.length) {
      el("video-library-grid").innerHTML = `<div class="empty-state">Скачанных видео пока нет.</div>`;
      return;
    }
    el("video-library-grid").innerHTML = list
      .map(
        (v) => `
        <div class="media-card">
          <div class="media-thumb-wrap" data-vlocal="${esc(v.path)}" data-vtitle="${esc(v.title)}" data-vartist="${esc(v.artist)}" data-vsubs="${esc(JSON.stringify(v.subtitle_paths || []))}">
            <img class="media-thumb" src="${FALLBACK_AVATAR}" alt="">
            <span class="media-dur">${esc(v.format)}</span>
          </div>
          <div class="media-info">
            <div class="media-title" title="${esc(v.title)}">${esc(v.title)}</div>
            <div class="media-meta">${esc(v.artist)} · ${fmtBytes(v.size_bytes)}</div>
            <div class="media-actions">
              <button class="btn btn-accent-outline btn-mini" type="button" data-vlocal="${esc(v.path)}" data-vtitle="${esc(v.title)}" data-vartist="${esc(v.artist)}" data-vsubs="${esc(JSON.stringify(v.subtitle_paths || []))}">▶ Открыть</button>
              <button class="btn btn-secondary btn-mini" type="button" data-video-tool="${esc(v.path)}">Звук и клипы</button>
                  <button class="q-icon-btn" type="button" data-del-lib="${esc(v.path)}" data-del-id="${esc(v.file_identity || "")}" title="Удалить">🗑</button>
            </div>
          </div>
        </div>
      `
      )
      .join("");
  }

  // ── Music Search (YT Music + SoundCloud + Spotify) & Artist / Probe ────

  function renderMusicTrackCard(t, idx, scope) {
    const activeTrack = musicQueue[musicIdx];
    const badgeCls = t.source === "soundcloud" ? "soundcloud" : t.source === "spotify" ? "spotify" : "ytmusic";
    const badgeLbl = t.source === "soundcloud" ? "SoundCloud" : t.source === "spotify" ? "Spotify" : "YT Music";
    const isPlaying = activeTrack && activeTrack.id === t.id && !activeTrack.is_local;
    const isFavOnline = Boolean(state && state.config && (state.config.online_favorites || []).some((x) => x.url === t.url));
    const metaParts = [t.artist, t.view_count_text || (t.published_ago && t.published_ago !== "YT Music" ? t.published_ago : "")].filter(Boolean);
    return `
      <div class="media-card ${isPlaying ? "playing-now" : ""}">
        <div class="media-thumb-wrap square" data-mplay="${idx}" data-mscope="${scope}">
          <img class="media-thumb" src="${esc(t.thumbnail_url || FALLBACK_AVATAR)}" alt="">
          ${t.duration_label ? `<span class="media-dur">${esc(t.duration_label)}</span>` : ""}
        </div>
        <div class="media-info">
          <div class="media-title" title="${esc(t.title)}">${esc(t.title)}</div>
          <div class="media-meta"><span class="src-badge ${badgeCls}">${badgeLbl}</span> ${esc(metaParts.join(" · "))}</div>
          <div class="media-actions">
            <button class="btn btn-accent-outline btn-mini" type="button" data-mplay="${idx}" data-mscope="${scope}">▶ Слушать</button>
            <button class="q-icon-btn ${isFavOnline ? "active" : ""}" type="button" data-mfav="${idx}" data-mscope="${scope}" title="В избранное (онлайн)">${isFavOnline ? "★" : "☆"}</button>
            <button class="q-icon-btn" type="button" data-mpl="${idx}" data-mscope="${scope}" title="В плейлист">≡</button>
            <button class="q-icon-btn" type="button" data-mnext="${idx}" data-mscope="${scope}" title="Играть следующим">⏭</button>
            <button class="q-icon-btn" type="button" data-mqueue="${idx}" data-mscope="${scope}" title="В конец очереди">＋≡</button>
            <button class="btn btn-primary btn-mini" type="button" data-mdl="${idx}" data-mscope="${scope}">⬇</button>
          </div>
        </div>
      </div>
    `;
  }

  function renderMusicAlbumCard(alb, idx, scope) {
    return `
      <div class="music-album-card" data-open-malbum="${idx}" data-malbum-scope="${scope}">
        <img class="music-album-cover" src="${esc(alb.thumbnail_url || FALLBACK_AVATAR)}" alt="">
        <div class="music-album-title" title="${esc(alb.title)}">${esc(alb.title)}</div>
        <div class="music-album-sub">${esc([alb.is_single_or_ep ? "EP / Сингл" : "Альбом", alb.year_text].filter(Boolean).join(" · "))}</div>
      </div>
    `;
  }

  function renderMusicArtistProfileView(s) {
    const ma = s.music_artist || {};
    const host = el("music-artist-view");
    window.__musicTrackScopes = window.__musicTrackScopes || {};
    window.__musicAlbumScopes = window.__musicAlbumScopes || {};

    if (ma.selected_album || ma.album_loading) {
      const alb = ma.selected_album;
      const sum = (alb && alb.summary) || {};
      const tracks = (alb && alb.tracks) || [];
      window.__musicTrackScopes.album = tracks;
      const fmtMap = { audio_mp3: "MP3", audio_flac: "FLAC", audio_m4a: "M4A", audio_opus: "OPUS", audio_source: "Исходный" };
      const defFmtLbl = fmtMap[s.config?.default_music_format] || "MP3";
      host.innerHTML = `
        <div class="channel-header-actions">
          <button id="btn-ma-album-back" class="btn btn-secondary btn-mini" type="button">← Назад</button>
          <div class="spacer"></div>
          ${tracks.length ? `<button id="btn-ma-play-all" data-play-scope="album" class="btn btn-accent-outline btn-mini" type="button">▶ Слушать всё</button>` : ""}
          ${tracks.length ? `<button id="btn-malbum-dl-all" class="btn btn-success btn-mini" type="button">⬇ Скачать альбом (${defFmtLbl})</button>` : ""}
        </div>
        <div class="spotify-banner">
          <img src="${esc(sum.thumbnail_url || FALLBACK_AVATAR)}" alt="">
          <div style="flex:1;min-width:0">
            <div class="card-badge">${esc(sum.is_single_or_ep ? "EP / СИНГЛ" : "АЛЬБОМ")}</div>
            <div class="info-primary">${esc(sum.title || "Релиз")}</div>
            <div class="info-secondary">${esc([sum.artist, sum.year_text, sum.track_count_text].filter(Boolean).join(" · "))}</div>
          </div>
        </div>
        ${ma.album_loading ? `<div class="empty-state">Загружаем треклист релиза...</div>` : ma.album_error ? `<div class="empty-state" style="color:var(--warning)">${esc(ma.album_error)}</div>` : `<div class="results-grid">${tracks.map((t, i) => renderMusicTrackCard(t, i, "album")).join("")}</div>`}
      `;
      return;
    }

    if (ma.loading) {
      host.innerHTML = `<button id="btn-ma-back" class="btn btn-secondary btn-mini" type="button">← К поиску</button><div class="empty-state">Загружаем статистику и релизы артиста...</div>`;
      return;
    }
    const p = ma.profile;
    if (!p) {
      host.innerHTML = `<button id="btn-ma-back" class="btn btn-secondary btn-mini" type="button">← К поиску</button><div class="empty-state" style="color:var(--warning)">${esc(ma.error || "Не удалось открыть профиль")}</div>`;
      return;
    }

    const sum = p.summary || {};
    const activeTracks = musicArtistTab === "latest" ? (p.latest_tracks || []) : (p.popular_tracks || []);
    window.__musicTrackScopes.artist = activeTracks;
    window.__musicAlbumScopes.artistLatest = p.latest_releases || [];
    window.__musicAlbumScopes.artistAlbums = p.albums || [];
    const statsPills = [sum.monthly_listeners_text, sum.subscriber_count_text, p.deezer_fans_text].filter(Boolean);

    host.innerHTML = `
      <div class="channel-header-actions">
        <button id="btn-ma-back" class="btn btn-secondary btn-mini" type="button">← К поиску</button>
        <div class="spacer"></div>
        ${p.albums?.length || p.latest_releases?.length ? '<button id="btn-discography" class="btn btn-secondary btn-mini" type="button">'+(discographyJob ? 'Отменить поиск' : 'Дискография')+'</button>' : ''}
        ${activeTracks.length && musicArtistTab !== "albums" ? `<button id="btn-ma-play-all" data-play-scope="artist" class="btn btn-primary btn-mini" type="button">▶ Воспроизвести всё</button>` : ""}
      </div>
      <div class="channel-banner-box">
        ${sum.banner_url ? `<img class="channel-banner-img" src="${esc(sum.banner_url)}" alt="">` : ""}
        <div class="channel-header-body">
          <img class="channel-avatar-lg" src="${esc(sum.avatar_url || FALLBACK_AVATAR)}" alt="">
          <div class="channel-header-meta">
            <div class="channel-title-lg">${esc(sum.name)} ${sum.spotify_url ? `<span class="src-badge spotify">Spotify</span>` : `<span class="src-badge ytmusic">YT Music</span>`}</div>
            ${statsPills.length ? `<div class="artist-stats-chips">${statsPills.map((st) => `<span class="stat-pill">${esc(st)}</span>`).join("")}</div>` : ""}
            ${p.description ? `<div class="channel-desc-text" style="margin-top:6px">${esc(p.description)}</div>` : ""}
          </div>
        </div>
      </div>
      <div class="channel-tabs">
        <button class="mode-chip ${musicArtistTab === "popular" ? "active" : ""}" data-ma-tab="popular" type="button">Популярное</button>
        <button class="mode-chip ${musicArtistTab === "latest" ? "active" : ""}" data-ma-tab="latest" type="button">Новое</button>
        <button class="mode-chip ${musicArtistTab === "albums" ? "active" : ""}" data-ma-tab="albums" type="button">Альбомы (${(p.albums || []).length})</button>
      </div>
      ${musicArtistTab === "albums"
        ? ((p.albums || []).length ? `<div class="music-albums-grid">${p.albums.map((a, i) => renderMusicAlbumCard(a, i, "artistAlbums")).join("")}</div>` : `<div class="empty-state">Альбомы не найдены</div>`)
        : `${musicArtistTab === "latest" && (p.latest_releases || []).length ? `<div class="music-section-head">Свежие релизы</div><div class="music-albums-carousel">${p.latest_releases.map((a, i) => renderMusicAlbumCard(a, i, "artistLatest")).join("")}</div>` : ""}
           <div class="results-grid">${activeTracks.length ? activeTracks.map((t, i) => renderMusicTrackCard(t, i, "artist")).join("") : `<div class="empty-state">Треки не найдены</div>`}</div>`
      }
    `;
  }

  function renderMusicSearch(s) {
    const ma = s.music_artist || {};
    el("music-artist-view").classList.toggle("hidden", !ma.open);
    el("music-search-view").classList.toggle("hidden", Boolean(ma.open));
    if (ma.open) {
      renderMusicArtistProfileView(s);
      return;
    }

    const search = s.search || {};
    const banner = el("spotify-collection-banner");
    const isMusicMode = ["ytmusic", "soundcloud", "spotify", "music_all", "music_tracks", "music_artists", "music_albums"].includes(search.mode);

    if (search.spotify_collection && isMusicMode) {
      const col = search.spotify_collection;
      banner.classList.remove("hidden");
      banner.innerHTML = `
        <img src="${esc(col.cover_url || FALLBACK_AVATAR)}" alt="">
        <div style="flex:1;min-width:0">
          <div class="card-badge" style="color:#1ed760">SPOTIFY ${col.kind === "album" ? "АЛЬБОМ" : "ПЛЕЙЛИСТ"}</div>
          <div class="info-primary">${esc(col.title)}</div>
          <div class="info-secondary">${esc(col.subtitle)} · Треков: ${(col.tracks || []).length}</div>
        </div>
        <button id="btn-sp-download-all" class="btn btn-success btn-mini" type="button">⬇ Скачать все треки</button>
      `;
    } else {
      banner.classList.add("hidden");
      banner.innerHTML = "";
    }

    if (!isMusicMode) {
      const cached = (window.__musicTrackScopes && window.__musicTrackScopes.search) || [];
      if (cached.length && activeMusicTab === "search") {
        el("music-search-results").innerHTML = cached.map((t, idx) => renderMusicTrackCard(t, idx, "search")).join("");
      }
      return;
    }
    if (search.loading) {
      el("music-artists-section").classList.add("hidden");
      el("music-albums-section").classList.add("hidden");
      el("music-search-results").innerHTML = `<div class="empty-state">Ищем артистов, альбомы и треки...</div>`;
      return;
    }
    if (search.error) {
      el("music-artists-section").classList.add("hidden");
      el("music-albums-section").classList.add("hidden");
      el("music-search-results").innerHTML = `<div class="empty-state" style="color:var(--warning)">${esc(search.error)}</div>`;
      return;
    }

    const artists = search.music_artists || [];
    const albums = search.music_albums || [];
    const items = search.videos || [];
    window.__musicTrackScopes = window.__musicTrackScopes || {};
    window.__musicAlbumScopes = window.__musicAlbumScopes || {};
    window.__musicTrackScopes.search = items;
    window.__musicAlbumScopes.search = albums;
    window.__musicArtistScope = artists;

    const artSec = el("music-artists-section");
    if (artists.length) {
      artSec.classList.remove("hidden");
      artSec.innerHTML = `
        <div class="music-section-head">Исполнители</div>
        <div class="music-artists-grid">
          ${artists.map((a, idx) => {
            const stats = [a.monthly_listeners_text, a.subscriber_count_text].filter(Boolean).join(" · ") || a.subtitle || "Исполнитель";
            return `
              <div class="music-artist-card" data-open-martist="${idx}">
                <div class="music-artist-banner">
                  ${a.banner_url ? `<img src="${esc(a.banner_url)}" alt="">` : ""}
                  <span class="music-artist-badge">${a.source === "spotify" ? "Spotify" : "Исполнитель"}</span>
                </div>
                <div class="music-artist-body">
                  <img class="music-artist-avatar" src="${esc(a.avatar_url || FALLBACK_AVATAR)}" alt="">
                  <div class="author-info">
                    <div class="author-title">${esc(a.name)}</div>
                    <div class="author-sub">${esc(stats)}</div>
                  </div>
                  <span class="btn btn-secondary btn-mini">Открыть ›</span>
                </div>
              </div>
            `;
          }).join("")}
        </div>
      `;
    } else {
      artSec.classList.add("hidden");
      artSec.innerHTML = "";
    }

    const albSec = el("music-albums-section");
    if (albums.length) {
      albSec.classList.remove("hidden");
      const useGrid = search.mode === "music_albums" || (!artists.length && !items.length);
      albSec.innerHTML = `
        <div class="music-section-head">Альбомы и релизы</div>
        <div class="${useGrid ? "music-albums-grid" : "music-albums-carousel"}">
          ${albums.map((alb, idx) => renderMusicAlbumCard(alb, idx, "search")).join("")}
        </div>
      `;
    } else {
      albSec.classList.add("hidden");
      albSec.innerHTML = "";
    }

    if (!items.length && !artists.length && !albums.length) {
      el("music-search-results").innerHTML = `<div class="empty-state">Ничего не найдено. Попробуйте другой запрос.</div>`;
      return;
    }

    el("music-search-results").innerHTML = items.map((t, idx) => renderMusicTrackCard(t, idx, "search")).join("");
  }

  let discographyJob = null;
  async function discography() {
    const artist = state.music_artist?.profile;
    if (!artist) return;
    const artistId = artist.summary.id;
    if (discographyJob) {
      const sameArtist = discographyJob.artistId === artistId;
      discographyJob.cancelled = true;
      if (sameArtist) return;
    }
    const releases = new Set([...(artist.albums || []), ...(artist.latest_releases || [])].map(a=>a.browse_id).filter(Boolean));
    const tracks = new Map(), job = {cancelled: false, artistId};
    const active = () => !job.cancelled && state.music_artist?.profile?.summary?.id === artistId;
    discographyJob = job;
    let failed = 0, index = 0;
    try {
      for (const browseId of releases) {
        if (!active()) return;
        const b=document.getElementById("btn-discography");
        index++;
        if (b) b.textContent = "Отменить · " + index + " / " + releases.size;
        const rows = await invoke("discography_release", {artistId,browseId}).catch(()=>[]);
        if (!rows.length) failed++;
        for (const row of rows) if (row.url && !tracks.has(row.url)) tracks.set(row.url,row);
        await new Promise(resolve=>setTimeout(resolve,240));
      }
      if (!active()) return;
      if (!tracks.size) return showToast("Не удалось получить список треков", "warning");
      if (window.confirm(artist.summary.name+" · релизов "+releases.size+" · недоступно "+failed+"\nДобавить в очередь "+tracks.size+" треков?")) {
        await call("enqueue_music_batch",{tracks:[...tracks.values()],format:state.config.default_music_format});
      }
    } finally {
      if (discographyJob === job) {
        discographyJob = null;
        if (document.getElementById("btn-discography")) document.getElementById("btn-discography").textContent="Дискография";
      }
    }
  }

  function renderMusicProbeModal(s) {
    const mp = s.music_probe || {};
    const bd = el("music-probe-backdrop");
    const open = Boolean(mp.open && !compactMiniMode);
    bd.classList.toggle("hidden", !open);
    bd.setAttribute("aria-hidden", open ? "false" : "true");
    if (!open) return;

    const fmtMap = { audio_mp3: "MP3", audio_flac: "FLAC", audio_m4a: "M4A", audio_opus: "OPUS", audio_source: "Исходный" };
    if (mp.probe_id !== currentProbeId) {
      currentProbeId = mp.probe_id;
      selectedProbeIdx = 0;
      const defFmt = (s.config && s.config.default_music_format) || "audio_mp3";
      el("probe-fmt-select").value = defFmt;
      el("probe-fmt-select").classList.add("hidden");
      el("probe-fmt-summary").textContent = `${fmtMap[defFmt] || "MP3"} (из Настроек)`;
      el("probe-use-sp-meta").checked = true;
    }

    const anc = mp.anchor || {};
    el("probe-anchor-summary").innerHTML = `
      <img src="${esc(anc.thumbnail_url || FALLBACK_AVATAR)}" alt="">
      <div style="flex:1;min-width:0">
        <div class="info-primary">${esc(anc.title || "")}</div>
        <div class="info-secondary">${esc([anc.artist, anc.duration_label].filter(Boolean).join(" · "))}</div>
      </div>
    `;

    const cands = mp.candidates || [];
    if (mp.loading) {
      el("probe-status-text").textContent = "Проверяем доступность трека на YT Music, SoundCloud и обложку...";
      el("probe-candidates-list").innerHTML = `<div class="empty-state">Ищем доступные версии...</div>`;
    } else if (!cands.length) {
      el("probe-status-text").textContent = "Подходящие открытые источники не найдены";
      el("probe-candidates-list").innerHTML = `<div class="empty-state">Попробуйте перепроверить или другой запрос</div>`;
    } else {
      el("probe-status-text").textContent = `${selectedProbeIdx === 0 ? "Автовыбор · лучшее совпадение" : "Источник выбран вручную"}`;
      if (selectedProbeIdx >= cands.length) selectedProbeIdx = 0;
      el("probe-candidates-list").innerHTML = cands.map((c, idx) => {
        const tr = c.entry || {};
        const isYtm = c.platform === "ytmusic";
        const isSel = idx === selectedProbeIdx;
        const subParts = [tr.artist, c.quality_badge].filter(Boolean).join(" · ");
        return `
          <div class="probe-cand-card ${isSel ? "selected" : ""}" data-pick-cand="${idx}">
            <div class="probe-cand-radio"></div>
            <div style="flex:1;min-width:0">
              <div style="display:flex;align-items:center;gap:6px;flex-wrap:wrap">
                <span class="src-badge ${isYtm ? "ytmusic" : "soundcloud"}">${isYtm ? "YT Music" : "SoundCloud"}</span>
                ${tr.duration_label ? `<span class="muted-note">${esc(tr.duration_label)}</span>` : ""}
                ${tr.view_count_text ? `<span class="muted-note">· ${esc(tr.view_count_text)}</span>` : ""}
              </div>
              <div class="info-primary" style="margin-top:2px">${esc(tr.title)}</div>
              <div class="info-secondary">${esc(subParts)}</div>
            </div>
            <button class="btn btn-accent-outline btn-mini" type="button" data-preview-cand="${idx}" title="Послушать">▶</button>
          </div>
        `;
      }).join("");
    }

    const sp = mp.spotify_metadata;
    el("probe-spotify-box").classList.toggle("hidden", !sp);
    if (sp) {
      el("probe-sp-sub").textContent = `${sp.artist || ""} — ${sp.title || ""}${sp.album ? " · " + sp.album : ""}`;
    }

    const picked = cands[selectedProbeIdx];
    const fmtVal = el("probe-fmt-select").value || "audio_mp3";
    const fmtLbl = fmtMap[fmtVal] || "MP3";
    const srcShort = picked ? (picked.platform === "ytmusic" ? "YTM" : "SC") : "";
    el("btn-probe-confirm").disabled = mp.loading || !picked;
    el("btn-probe-confirm").textContent = srcShort ? `⬇ Скачать (${srcShort} · ${fmtLbl})` : `⬇ Скачать`;
  }

  function renderMusicLibrary(s) {
    window.__visibleLibTracks = [];
    window.__musicTrackScopes = window.__musicTrackScopes || {};
    window.__musicTrackScopes.libOnline = [];
    const allTracks = s.music_library || [];
    const favSet = new Set(((s.config && s.config.music_favorites) || []).map(normPathKey));
    const onlineFavs = (s.config && s.config.online_favorites) || [];
    const pls = (s.config && s.config.music_playlists) || [];
    const stats = (s.config && s.config.play_stats) || [];
    const filter = (el("music-lib-filter").value || "").trim().toLowerCase();
    const sortBy = el("music-lib-sort").value || "newest";

    el("playlists-bar").classList.toggle("hidden", activeLibFilter !== "playlists" || Boolean(openPlaylistId));
    const statsPane = el("music-stats-pane");
    if (statsPane) statsPane.classList.toggle("hidden", activeLibFilter !== "stats");
    const playAllBtn = el("btn-play-all-lib");
    if (playAllBtn) {
      const hidePlayAll = activeLibFilter === "stats" || (activeLibFilter === "playlists" && !openPlaylistId);
      playAllBtn.classList.toggle("hidden", hidePlayAll);
      playAllBtn.disabled = hidePlayAll;
    }

    if (activeLibFilter === "stats") {
      el("music-library-list").innerHTML = "";
      const totalPlays = stats.reduce((a, x) => a + Number(x.play_count || 0), 0);
      const totalMin = Math.round(stats.reduce((a, x) => a + Number(x.total_seconds || 0), 0) / 60);
      const topSorted = [...stats].sort((a, b) => (b.play_count - a.play_count) || (b.total_seconds - a.total_seconds));
      statsPane.innerHTML = `
        <div class="stats-grid">
          ${[7,30,365].map(span => {
            const day = Math.floor(Date.now()/86400000);
            const rows = Object.entries(s.config.listening_days || {}).filter(([d]) => d <= day && d > day-span);
            const sum = idx => rows.reduce((a,[,v]) => a + Number(v[idx] || 0),0);
            return '<div class="stat-card"><div class="stat-card-num">'+Math.floor(sum(1)/60)+' мин</div><div class="stat-card-lbl">'+span+' дней · ▶ '+sum(0)+'</div></div>';
          }).join("")}
          <div class="stat-card"><div class="stat-card-num">${allTracks.length}</div><div class="stat-card-lbl">Скачанных треков</div></div>
          <div class="stat-card"><div class="stat-card-num">${totalPlays}</div><div class="stat-card-lbl">Всего прослушиваний</div></div>
          <div class="stat-card"><div class="stat-card-num">${totalMin} мин</div><div class="stat-card-lbl">Время прослушивания</div></div>
          <div class="stat-card"><div class="stat-card-num">${pls.length}</div><div class="stat-card-lbl">Плейлистов</div></div>
        </div>
        <div class="pane-header" style="margin-bottom:8px">
          <span class="section-title">🔥 Топ прослушиваемых треков</span>
          <button id="btn-clear-stats" class="btn btn-ghost btn-mini" type="button">Очистить статистику</button>
        </div>
        <div class="upnext-list">${topSorted.length ? topSorted.slice(0, 20).map((st, idx) => `
          <div class="upnext-row">
            <span class="q-badge">#${idx + 1}</span>
            <div class="upnext-meta">
              <div class="upnext-title">${esc(st.title || st.key)}</div>
              <div class="upnext-sub">${esc(st.artist || "—")} · Прослушиваний: ${st.play_count} · ${Math.max(1, Math.round((st.total_seconds || 0) / 60))} мин</div>
            </div>
          </div>`).join("") : `<div class="empty-state">Статистика пока пуста — послушайте несколько треков.</div>`}
        </div>
      `;
      return;
    }

    if (activeLibFilter === "playlists" && !openPlaylistId) {
      el("playlists-bar").innerHTML = pls.length
        ? pls
            .map(
              (pl) => `
              <div class="playlist-card">
                <div style="min-width:0">
                  <div class="info-primary">${esc(pl.name)}</div>
                  <div class="info-secondary">Треков: ${(pl.track_paths || []).length + (pl.online_tracks || []).length}</div>
                </div>
                <div class="pane-actions">
                  <button class="btn btn-secondary btn-mini" type="button" data-open-pl="${esc(pl.id)}">Открыть</button>
                  <button class="q-icon-btn" type="button" data-ren-pl="${esc(pl.id)}" title="Переименовать">✎</button>
                  <button class="q-icon-btn" type="button" data-exp-m3u="${esc(pl.id)}" title="Экспорт M3U8">📤</button>
                  <button class="q-icon-btn" type="button" data-del-pl="${esc(pl.id)}" title="Удалить">🗑</button>
                </div>
              </div>
            `
            )
            .join("")
        : `<div class="empty-state">Плейлистов пока нет. Нажмите «+ Плейлист» или «📥 M3U».</div>`;
      el("music-library-list").innerHTML = "";
      return;
    }

    const statMap = new Map(stats.map((st) => [normPathKey(st.key), st]));
    let list = [...allTracks];
    let preserveOrder = false;
    let activeOnlineItems = [];
    if (activeLibFilter === "favorites") {
      list = list.filter((t) => favSet.has(normPathKey(t.path)));
      activeOnlineItems = onlineFavs;
    } else if (activeLibFilter === "playlists" && openPlaylistId) {
      const pl = pls.find((p) => p.id === openPlaylistId);
      const byPath = new Map(allTracks.map((t) => [normPathKey(t.path), t]));
      list = ((pl && pl.track_paths) || [])
        .map((p, origIdx) => {
          const item = byPath.get(normPathKey(p));
          return item ? { ...item, _plOrigIdx: origIdx } : null;
        })
        .filter(Boolean);
      activeOnlineItems = (pl && pl.online_tracks) || [];
      preserveOrder = true;
    } else if (activeLibFilter === "recent") {
      list = list
        .map((t) => ({ t, ts: (statMap.get(normPathKey(t.path))?.last_played_epoch) || 0 }))
        .filter((x) => x.ts > 0)
        .sort((a, b) => b.ts - a.ts)
        .map((x) => x.t);
      preserveOrder = true;
    } else if (activeLibFilter === "top") {
      list = list
        .map((t) => ({ t, cnt: (statMap.get(normPathKey(t.path))?.play_count) || 0 }))
        .filter((x) => x.cnt > 0)
        .sort((a, b) => b.cnt - a.cnt)
        .map((x) => x.t);
      preserveOrder = true;
    }

    if (filter) {
      list = list.filter(
        (t) =>
          t.title.toLowerCase().includes(filter) ||
          t.artist.toLowerCase().includes(filter) ||
          t.album.toLowerCase().includes(filter) ||
          (t.genre || "").toLowerCase().includes(filter)
      );
      activeOnlineItems = activeOnlineItems.filter(
        (t) =>
          (t.title || "").toLowerCase().includes(filter) ||
          (t.artist || "").toLowerCase().includes(filter)
      );
    }

    if (!preserveOrder) {
      list.sort((a, b) => {
        if (sortBy === "title") return a.title.localeCompare(b.title);
        if (sortBy === "artist") return a.artist.localeCompare(b.artist);
        if (sortBy === "size") return b.size_bytes - a.size_bytes;
        return b.modified_epoch - a.modified_epoch;
      });
    }

    if (!list.length && !activeOnlineItems.length) {
      el("music-library-list").innerHTML = `
        <div class="empty-state">
          ${openPlaylistId ? `<button id="btn-back-playlists" class="btn btn-secondary btn-mini" type="button">← К плейлистам</button><br/><br/>В этом плейлисте пока пусто.` : "В этом разделе пока пусто."}
        </div>`;
      return;
    }

    const activeTrack = musicQueue[musicIdx];
    const openPlObj = openPlaylistId ? pls.find((p) => p.id === openPlaylistId) : null;
    const headerHtml = openPlObj
      ? `<div style="grid-column:1/-1;display:flex;align-items:center;gap:8px;flex-wrap:wrap"><button id="btn-back-playlists" class="btn btn-secondary btn-mini" type="button">← К плейлистам</button><strong>${esc(openPlObj.name)}</strong><div class="spacer"></div><button class="btn btn-secondary btn-mini" type="button" data-ren-pl="${esc(openPlObj.id)}">✎ Переименовать</button><button class="btn btn-secondary btn-mini" type="button" data-exp-m3u="${esc(openPlObj.id)}">📤 Экспорт M3U8</button></div>`
      : "";

    window.__musicTrackScopes = window.__musicTrackScopes || {};
    window.__musicTrackScopes.libOnline = activeOnlineItems;

    const onlineHtml = activeOnlineItems.length
      ? `<div style="grid-column:1/-1" class="music-section-head">Онлайн-треки (${activeOnlineItems.length})</div>` +
        activeOnlineItems.map((ot, i) => renderMusicTrackCard(ot, i, "libOnline")).join("")
      : "";

    el("music-library-list").innerHTML =
      headerHtml +
      list
        .map((t, idx) => {
          const isFav = favSet.has(normPathKey(t.path));
          const isPlaying = activeTrack && activeTrack.path && normPathKey(activeTrack.path) === normPathKey(t.path);
          const prevOrig = idx > 0 ? list[idx - 1]._plOrigIdx : -1;
          const nextOrig = idx + 1 < list.length ? list[idx + 1]._plOrigIdx : -1;
          const curOrig = t._plOrigIdx ?? idx;
          const moveBtns = openPlObj
            ? `${idx > 0 && prevOrig >= 0 ? `<button class="q-icon-btn" type="button" data-plmove="${esc(openPlObj.id)}:${curOrig}:${prevOrig}" title="Выше">▲</button>` : ""}${idx + 1 < list.length && nextOrig >= 0 ? `<button class="q-icon-btn" type="button" data-plmove="${esc(openPlObj.id)}:${curOrig}:${nextOrig}" title="Ниже">▼</button>` : ""}`
            : "";
          return `
            <div class="media-card ${isPlaying ? "playing-now" : ""}">
              <div class="media-thumb-wrap square" data-libplay="${idx}">
                <img class="media-thumb" src="${esc(t.cover_url || FALLBACK_AVATAR)}" alt="">
                ${t.duration_label ? `<span class="media-dur">${esc(t.duration_label)}</span>` : ""}
              </div>
              <div class="media-info">
                <div class="media-title" title="${esc(t.title)}">${esc(t.title)}</div>
                <div class="media-meta"><span class="src-badge local">${esc(t.format)}</span>${t.has_lrc ? ` <span class="src-badge lrc" title="Есть локальный .lrc текст">LRC</span>` : ""} ${esc(t.artist)}${t.album ? " · " + esc(t.album) : ""}${t.genre ? " · " + esc(t.genre) : ""}</div>
                <div class="media-actions">
                  <button class="btn btn-accent-outline btn-mini" type="button" data-libplay="${idx}">▶</button>
                  <button class="q-icon-btn" type="button" data-libnext="${idx}" title="Играть следующим">⏭</button>
                  <button class="q-icon-btn" type="button" data-libqueue="${idx}" title="Добавить в очередь">＋</button>
                  ${moveBtns}
                  <button class="q-icon-btn ${isFav ? "active" : ""}" type="button" data-libfav="${esc(t.path)}" title="Избранное">${isFav ? "★" : "☆"}</button>
                  <button class="q-icon-btn" type="button" data-liblyrics="${esc(t.path)}" title="Текст песни (.lrc)">🎤</button>
                  <button class="q-icon-btn" type="button" data-libpl="${esc(t.path)}" title="В плейлист">≡</button>
                  <button class="q-icon-btn" type="button" data-libedit="${esc(t.path)}" title="Теги и обложка">✎</button>
                  <button class="q-icon-btn" type="button" data-del-lib="${esc(t.path)}" data-del-id="${esc(t.file_identity || "")}" title="Удалить">🗑</button>
                </div>
              </div>
            </div>
          `;
        })
        .join("") +
      onlineHtml;

    window.__visibleLibTracks = list;
  }

  // ── Format Prompt, Updates, Online Video Player ─────────────────────────

  function renderPrompt(s) {
    const p = s.prompt || {};
    const bd = el("prompt-backdrop");
    const open = Boolean(p.open && !compactMiniMode);
    bd.classList.toggle("hidden", !open);
    bd.setAttribute("aria-hidden", open ? "false" : "true");
    if (!open) return;

    if (p.prompt_id !== currentPromptId) {
      currentPromptId = p.prompt_id;
      promptAutoFallbackAppliedId = 0;
      currentPlaylistKey = "";
      currentAudioKey = "";
      selPlaylist.clear();
      selAudio = (s.config && s.config.video_audio) || "original";
      const defVid = (s.config && s.config.video_formats && s.config.video_formats.length) ? s.config.video_formats : ["max"];
      selVideo = new Set(defVid);
      selMusic = new Set();
      promptSubs = Boolean(s.config.download_subtitles);
      promptSponsor = s.config.sponsorblock_enabled !== false;
      el("prompt-subtitles").checked = promptSubs;
      el("prompt-sponsorblock").checked = promptSponsor;
    }

    el("prompt-summary").textContent = p.title || "";
    const statusEl = el("prompt-probe-status");
    statusEl.className = "prompt-probe-status";
    if (p.loading_formats) {
      statusEl.textContent = "Проверяем доступные форматы и озвучки...";
    } else if (p.probe_error) {
      statusEl.className = "prompt-probe-status error";
      statusEl.textContent = `Не удалось проверить форматы: ${p.probe_error}`;
    } else if (p.metadata) {
      const m = p.metadata;
      statusEl.textContent = `${m.channel || "—"} ${m.max_height ? "· до " + m.max_height + "p" : ""} ${m.has_ru_audio ? "· Русская озвучка найдена" : ""}`;
    }

    const m = p.metadata;
    const availV = m && m.formats_probed ? m.available_video_qualities : VIDEO_QUALS.map((x) => x[0]);
    const availM = m && m.formats_probed ? m.available_music_qualities : MUSIC_QUALS.map((x) => x[0]);
    if (m && m.formats_probed) {
      for (const q of [...selVideo]) {
        if (!availV.includes(q)) selVideo.delete(q);
      }
      for (const q of [...selMusic]) {
        if (!availM.includes(q)) selMusic.delete(q);
      }
      if (m.is_music && availM.length > 0 && promptAutoFallbackAppliedId !== p.prompt_id) {
        promptAutoFallbackAppliedId = p.prompt_id;
        selVideo.clear();
        selMusic.clear();
        const defMus = s.config?.default_music_format && availM.includes(s.config.default_music_format)
          ? s.config.default_music_format
          : availM[0];
        selMusic.add(defMus);
      } else if (selVideo.size === 0 && selMusic.size === 0 && promptAutoFallbackAppliedId !== p.prompt_id) {
        promptAutoFallbackAppliedId = p.prompt_id;
        if ((m.is_music || availV.length === 0) && availM.length > 0) {
          const defMus = s.config?.default_music_format && availM.includes(s.config.default_music_format)
            ? s.config.default_music_format
            : availM[0];
          selMusic.add(defMus);
        } else if (availV.length > 0) {
          selVideo.add(availV.includes("max") ? "max" : availV[availV.length - 1]);
        }
      }
    }

    el("prompt-video-chips").innerHTML = VIDEO_QUALS.filter(([q]) => availV.includes(q))
      .map(([q, lbl]) => {
        const note = m && m.video_format_notes && m.video_format_notes[q] ? ` (${m.video_format_notes[q]})` : "";
        return `<button class="format-chip ${selVideo.has(q) ? "selected" : ""}" data-pq="v:${q}" type="button">${lbl}${esc(note)}</button>`;
      })
      .join("") || `<span class="muted-note">Только аудио</span>`;

    el("prompt-music-chips").innerHTML = MUSIC_QUALS.filter(([q]) => availM.includes(q))
      .map(([q, lbl]) => `<button class="format-chip ${selMusic.has(q) ? "selected" : ""}" data-pq="m:${q}" type="button">${lbl}${esc(m?.music_format_notes?.[q]?.match(/ · ≈.+$/)?.[0] || "")}</button>`)
      .join("");

    const tracks = (m && m.available_audio_tracks && m.available_audio_tracks.length)
      ? m.available_audio_tracks
      : [
          { code: "original", label: "Оригинал" },
          { code: "ru", label: "Русский (ru)" },
          { code: "en", label: "English (en)" },
        ];
    if (!p.loading_formats && !tracks.some((t) => t.code === selAudio)) {
      selAudio = tracks[0].code;
    }
    el("prompt-audio-chips").innerHTML = tracks
      .map((t) => `<button class="format-chip ${selAudio === t.code ? "selected" : ""}" data-paudio="${esc(t.code)}" type="button">${esc(t.label)}</button>`)
      .join("");
    const hideAudioTrackBox = Boolean(m && m.is_music) || selVideo.size === 0;
    const audioBox = el("prompt-audio-chips").closest(".group-box");
    if (audioBox) audioBox.classList.toggle("hidden", hideAudioTrackBox);

    const firstUrl = String((p.urls && p.urls[0]) || "");
    const isSpotifyUrl = /(?:open|play)\.spotify\.com|spotify\.link/i.test(firstUrl);
    el("btn-prompt-confirm").disabled = Boolean(p.loading_formats) || (selVideo.size === 0 && selMusic.size === 0);
    el("btn-prompt-play").classList.toggle("hidden", (p.urls || []).length !== 1 || p.is_playlist || Boolean(m && m.is_music) || isSpotifyUrl);
    el("prompt-playlist-section").classList.toggle("hidden", !p.is_playlist);
    const followed=s.config.watched_music?.find(l=>l.url===firstUrl);
    el("btn-watch-music").classList.toggle("hidden", !p.is_playlist || !p.playlist_loaded || !p.playlist_entries?.length);
    el("btn-watch-music").textContent=followed?"✓ Новые треки · отключить":"Автозагрузка только новых треков";
    if (p.is_playlist && p.playlist_loaded) {
      const entries = p.playlist_entries || [];
      el("btn-pl-all").classList.toggle("hidden", entries.length === 0);
      el("btn-pl-none").classList.toggle("hidden", entries.length === 0);
      el("playlist-list").classList.toggle("hidden", entries.length === 0);
      if (currentPlaylistKey !== String(entries.length)) {
        currentPlaylistKey = String(entries.length);
        entries.forEach((e) => selPlaylist.add(e.url));
      }
      el("playlist-status").textContent = entries.length
        ? `Выбрано ${selPlaylist.size} из ${entries.length}`
        : "Список элементов пуст — будет загружена основная ссылка.";
      el("playlist-list").innerHTML = entries
        .map(
          (e) => `<label class="pl-row"><input type="checkbox" data-pl-url="${esc(e.url)}" ${selPlaylist.has(e.url) ? "checked" : ""}/><span>${esc(e.title)}</span><span class="spacer"></span><span class="muted-note">${esc(e.duration_label || e.duration_str || "")}</span></label>`
        )
        .join("");
    } else {
      el("btn-pl-all").classList.add("hidden");
      el("btn-pl-none").classList.add("hidden");
      el("playlist-list").classList.add("hidden");
      el("playlist-list").innerHTML = "";
      el("playlist-status").textContent = p.loading_playlist ? "Загрузка списка плейлиста..." : "";
    }
  }

  function formatBytesMb(bytes) {
    if (!bytes || bytes <= 0) return "";
    const mb = bytes / (1024 * 1024);
    return mb >= 100 ? `${mb.toFixed(0)} МБ` : `${mb.toFixed(1)} МБ`;
  }

  function renderUpdatesStatus(s) {
    const up = s.updates || {};
    const banner = el("update-ready-banner");
    const promptBd = el("update-prompt-backdrop");
    const playerOpen = Boolean(s.player && s.player.open);

    const readyVer = up.ready_version || "";
    const showBanner = Boolean(readyVer && !up.applying && !up.restart_prompt_open);
    banner.classList.toggle("hidden", !showBanner);
    if (showBanner) {
      el("update-banner-text").textContent = `🚀 Обновление ${readyVer} скачано и готово к установке`;
    }

    const showPrompt = Boolean(readyVer && up.restart_prompt_open && !up.applying && !playerOpen && !compactMiniMode);
    promptBd.classList.toggle("hidden", !showPrompt);
    promptBd.setAttribute("aria-hidden", showPrompt ? "false" : "true");
    if (showPrompt) {
      el("update-prompt-title").textContent = `🚀 Обновление ${readyVer} загружено`;
      el("update-prompt-body").textContent = `Новая версия ${readyVer} скачана и проверена. Перезапустить YT Downloader для применения обновления?`;
      const warnEl = el("update-prompt-warn");
      if (s.downloading) {
        warnEl.textContent = "Сейчас выполняется загрузка в очереди — перезапуск прервёт активные задачи. Можно нажать «Позже» и обновиться после завершения.";
        warnEl.classList.remove("hidden");
      } else {
        warnEl.classList.add("hidden");
      }
      const notesEl = el("update-prompt-notes");
      if (up.info && up.info.notes) {
        notesEl.textContent = up.info.notes;
        notesEl.classList.remove("hidden");
      } else {
        notesEl.classList.add("hidden");
      }
    }

    const btnCheck = el("btn-check-updates");
    if (btnCheck) {
      btnCheck.disabled = Boolean(up.checking || up.downloading || up.applying);
    }
    const btnYtDlp = el("btn-update-ytdlp");
    if (btnYtDlp) {
      btnYtDlp.disabled = Boolean(up.updating_ytdlp);
    }

    const box = el("ota-status-box");
    const hasContent = Boolean(
      up.checking ||
      up.downloading ||
      up.applying ||
      up.ready_version ||
      up.updating_ytdlp ||
      up.info ||
      up.error ||
      up.ytdlp_message
    );
    if (!hasContent) {
      box.classList.add("hidden");
      return;
    }
    box.classList.remove("hidden");

    const parts = [];
    if (up.applying) {
      parts.push("⏳ Закрытие клиента и применение обновления...");
    } else if (up.checking) {
      parts.push("🔍 Проверка релиза на GitHub...");
    }

    if (up.downloading) {
      const pct = Math.max(0, Math.min(100, Number(up.download_percent || 0)));
      const dlMb = formatBytesMb(up.downloaded_bytes);
      const totMb = formatBytesMb(up.total_bytes || (up.info && up.info.asset_size_bytes));
      const sizeStr = totMb ? `${dlMb || "0 МБ"} / ${totMb}` : (dlMb || "загрузка...");
      const verTag = (up.info && up.info.tag_name) ? ` ${esc(up.info.tag_name)}` : "";
      parts.push(`<div><strong>⬇ Скачивание обновления${verTag}...</strong></div>`);
      parts.push(
        `<div class="ota-progress-wrap">` +
          `<div class="ota-progress-head"><span>${Math.round(pct)}%</span><span>${esc(sizeStr)}</span></div>` +
          `<div class="progress-track"><div class="progress-fill" style="width:${pct.toFixed(1)}%"></div></div>` +
        `</div>`
      );
    } else if (up.ready_version && !up.applying) {
      parts.push(`<div><strong style="color:var(--success)">✓ Обновление ${esc(up.ready_version)} скачано и готово к установке</strong></div>`);
      parts.push(
        `<div class="ota-actions-row">` +
          `<button id="btn-apply-update-settings" class="btn btn-success btn-mini" type="button">🔄 Перезапустить и обновить</button>` +
        `</div>`
      );
    } else if (up.info) {
      const info = up.info;
      const sizeLabel = formatBytesMb(info.asset_size_bytes);
      if (info.is_newer_than_current) {
        parts.push(
          `<div><strong style="color:var(--success)">Доступна новая версия ${esc(info.tag_name)}</strong>` +
          `${info.asset_name ? ` (${esc(info.asset_name)}${sizeLabel ? ` · ${sizeLabel}` : ""})` : ""}</div>`
        );
        if (info.asset_url) {
          parts.push(
            `<div class="ota-actions-row">` +
              `<button id="btn-download-update" class="btn btn-primary btn-mini" type="button">⬇ Скачать обновление${sizeLabel ? ` (${sizeLabel})` : ""}</button>` +
            `</div>`
          );
        } else {
          parts.push(`<div class="muted-note">В релизе ещё нет готового .exe файла.</div>`);
        }
      } else {
        parts.push(`<div>Установлена актуальная версия (${esc(info.tag_name)}).</div>`);
      }
      if (info.notes) {
        parts.push(`<div class="ota-notes">${esc(info.notes)}</div>`);
      }
    }

    if (up.updating_ytdlp) parts.push("<div>Обновление встроенного yt-dlp.exe...</div>");
    if (up.ytdlp_message) parts.push(`<div>yt-dlp: ${esc(up.ytdlp_message)}</div>`);
    if (up.error) parts.push(`<div style="color:var(--warning)">${esc(up.error)}</div>`);

    box.innerHTML = parts.join("");
  }

  function decodeHtmlEntities(str) {
    return String(str || "")
      .replace(/&nbsp;/gi, " ")
      .replace(/&quot;/gi, '"')
      .replace(/&#39;|&apos;/gi, "'")
      .replace(/&lt;/gi, "<")
      .replace(/&gt;/gi, ">")
      .replace(/&amp;/gi, "&");
  }

  function parseSrtToCues(srtText) {
    const blocks = String(srtText || "").replace(/\r/g, "").split(/\n[ \t]*\n+/);
    const cues = [];
    const toSec = (t) => {
      const m3 = /(\d+):(\d+):(\d+)[,.](\d+)/.exec(t);
      if (m3) return +m3[1] * 3600 + +m3[2] * 60 + +m3[3] + Number(`0.${m3[4]}`);
      const m2 = /(\d+):(\d+)[,.](\d+)/.exec(t);
      if (m2) return +m2[1] * 60 + +m2[2] + Number(`0.${m2[3]}`);
      return 0;
    };
    for (const b of blocks) {
      const lines = b.split("\n").filter(Boolean);
      const timeIdx = lines.findIndex((l) => l.includes("-->"));
      if (timeIdx < 0) continue;
      const [s, e] = lines[timeIdx].split("-->");
      const text = decodeHtmlEntities(
        lines
          .slice(timeIdx + 1)
          .join("\n")
          .replace(/<[^>]+>/g, "")
      ).trim();
      if (text) cues.push({ start: toSec(s), end: toSec(e), text });
    }
    return cues;
  }

  function showVideoHud(text) {
    const hud = el("player-hud");
    if (!hud) return;
    hud.textContent = text;
    hud.classList.remove("hidden");
    clearTimeout(videoHudTimer);
    videoHudTimer = setTimeout(() => hud.classList.add("hidden"), 950);
  }

  async function loadVideoSubtitleTrack(subUrls, idx) {
    const mySubSeq = ++subReqSeq;
    videoSubsCues = [];
    const subOv = el("player-subtitles-overlay");
    if (subOv) {
      subOv.textContent = "";
      subOv.classList.add("hidden");
    }
    if (!subUrls || idx < 0 || idx >= subUrls.length) return;
    try {
      const resp = await fetch(subUrls[idx]);
      if (mySubSeq !== subReqSeq) return;
      if (resp.ok) {
        const text = await resp.text();
        if (mySubSeq !== subReqSeq) return;
        videoSubsCues = parseSrtToCues(text);
      }
    } catch (_) {}
  }

  async function renderOnlinePlayer(s) {
    const pl = s.player || {};
    const bd = el("player-backdrop");
    const open = Boolean(pl.open && !compactMiniMode);
    bd.classList.toggle("hidden", !open);
    if (!open) {
      videoSeekDragging = false;
      currentVideoUrls = [];
      currentVideoSubIdx = -1;
      const subSel = el("player-sub-select");
      if (subSel) subSel.innerHTML = `<option value="-1">Субтитры: Выкл</option>`;
      const pSeek = el("player-seek");
      if (pSeek) pSeek.value = "0";
      const ptCur = el("player-time-cur");
      if (ptCur) ptCur.textContent = "0:00";
      const ptDur = el("player-time-dur");
      if (ptDur) ptDur.textContent = "0:00";
      const pvEl = el("player-video");
      if (pvEl) pvEl.onloadedmetadata = null;
      const paEl = el("player-audio");
      if (paEl) paEl.onloadedmetadata = null;
      if (loadedVideoSrc) {
        if (currentVideoKey && pvEl && pvEl.duration >= 60) {
          const curS = Math.floor(pvEl.currentTime || 0);
          const saveS = curS > 5 && curS < pvEl.duration - 10 ? curS : 0;
          if (state?.config) {
            state.config.video_positions = state.config.video_positions || {};
            if (saveS > 0) state.config.video_positions[currentVideoKey] = saveS;
            else delete state.config.video_positions[currentVideoKey];
          }
          invoke("save_video_position", { key: currentVideoKey, seconds: saveS }).catch(() => {});
        }
        if (document.fullscreenElement) document.exitFullscreen?.().catch(() => {});
        if (document.pictureInPictureElement) document.exitPictureInPicture?.().catch(() => {});
        loadedVideoSrc = "";
        currentVideoKey = "";
        waitingDashAudio = false;
        dashPausedForAudio = false;
        playerLocalMediaError = "";
        subReqSeq += 1;
        videoSubsCues = [];
        const subOv = el("player-subtitles-overlay");
        if (subOv) {
          subOv.textContent = "";
          subOv.classList.add("hidden");
        }
        el("player-video").pause();
        el("player-audio").pause();
        el("player-video").removeAttribute("src");
        el("player-audio").removeAttribute("src");
        el("player-video").load();
        el("player-audio").load();
      }
      return;
    }
    el("player-title").textContent = pl.title || "Проигрыватель";
    el("player-sub").textContent = [pl.artist, pl.height ? `${pl.height}p ${Math.round(pl.fps || 30)}fps` : ""].filter(Boolean).join(" · ");
    const dlBtn = el("btn-player-download");
    if (dlBtn) dlBtn.classList.toggle("hidden", !/^https?:\/\//i.test(pl.url || ""));
    el("player-loading").classList.toggle("hidden", !pl.loading);
    const effErr = pl.error || playerLocalMediaError;
    el("player-error").classList.toggle("hidden", !effErr);
    if (effErr) el("player-error").textContent = effErr;

    if (pl.stream_url && pl.stream_url !== loadedVideoSrc) {
      playerLocalMediaError = "";
      el("player-error").classList.add("hidden");
      stopCrossfadeTransition();
      curAudio()?.pause();
      const myVideoSrc = pl.stream_url;
      loadedVideoSrc = myVideoSrc;
      currentVideoKey = pl.url || pl.title || "";
      currentVideoUrls = pl.subtitle_urls || [];
      currentVideoSubIdx = currentVideoUrls.length ? 0 : -1;
      const subSel = el("player-sub-select");
      if (subSel) {
        subSel.classList.toggle("hidden", !currentVideoUrls.length);
        subSel.innerHTML = `<option value="-1">Субт: выкл</option>` + currentVideoUrls.map((u, i) => {
          const langMatch = String(u || "").match(/\.([a-z]{2,3}(?:-[a-z0-9]+)?)\.(?:srt|vtt)(?:$|[&#?])/i);
          const lbl = langMatch ? `Субт (${langMatch[1].toUpperCase()})` : `Субт #${i + 1}`;
          return `<option value="${i}" ${i === 0 ? "selected" : ""}>${lbl}</option>`;
        }).join("");
      }
      if (currentVideoUrls.length) {
        await loadVideoSubtitleTrack(currentVideoUrls, 0);
        if (loadedVideoSrc !== myVideoSrc) return;
      } else {
        videoSubsCues = [];
      }
      const v = el("player-video");
      const a = el("player-audio");
      const savedSec = Number((state?.config?.video_positions || {})[currentVideoKey] || 0);
      v.pause();
      a.pause();
      dashPausedForAudio = false;
      v.src = myVideoSrc;
      if (pl.audio_stream_url) {
        waitingDashAudio = true;
        v.muted = true;
        a.muted = false;
        a.volume = Number(el("player-vol")?.value ?? 1);
        a.src = pl.audio_stream_url;
      } else {
        waitingDashAudio = false;
        v.muted = false;
        a.muted = false;
        v.volume = Number(el("player-vol")?.value ?? 1);
        a.removeAttribute("src");
        a.load();
      }
      const volNow = Number(el("player-vol")?.value ?? 1);
      const spdNow = Number(el("player-speed")?.value || 1);
      v.defaultPlaybackRate = spdNow;
      v.playbackRate = spdNow;
      if (waitingDashAudio) {
        a.defaultPlaybackRate = spdNow;
        a.playbackRate = spdNow;
      }
      const mb = el("btn-player-mute");
      if (mb) mb.textContent = volNow === 0 ? "🔇" : "🔊";
      v.onloadedmetadata = () => {
        const spdMeta = Number(el("player-speed")?.value || 1);
        v.defaultPlaybackRate = spdMeta;
        v.playbackRate = spdMeta;
        if (waitingDashAudio) {
          a.defaultPlaybackRate = spdMeta;
          a.playbackRate = spdMeta;
        }
        if (savedSec > 5 && v.duration && savedSec < v.duration - 10) {
          v.currentTime = savedSec;
          if (waitingDashAudio && a.readyState >= 1) a.currentTime = savedSec;
          showVideoHud(`Продолжить с ${fmtTime(savedSec)}`);
        }
      };
      a.onloadedmetadata = () => {
        if (waitingDashAudio) {
          const spdMeta = Number(el("player-speed")?.value || 1);
          a.defaultPlaybackRate = spdMeta;
          a.playbackRate = spdMeta;
          if (v.currentTime > 0.5 && Math.abs(a.currentTime - v.currentTime) > 0.4) {
            a.currentTime = v.currentTime;
          }
        }
      };
      if (waitingDashAudio) {
        v.play().then(() => a.play().catch(() => {})).catch(() => {});
      } else {
        v.play().catch(() => {});
      }
    }
  }

  function showSettingsModal() {
    if (!state) return;
    const cfg = state.config;
    const audioOpts = [
      ["original", "Оригинал (без автодубляжа)"],
      ["ru", "Русский (ru)"],
      ["en", "English (en)"],
    ];
    el("cfg-video-audio").innerHTML = audioOpts.map(([v, l]) => `<option value="${v}">${l}</option>`).join("");
    el("cfg-video-audio").value = cfg.video_audio || "original";
    el("cfg-video-dir").value = cfg.video_dir || "";
    el("cfg-music-dir").value = cfg.music_dir || "";
    el("cfg-download-subtitles").checked = Boolean(cfg.download_subtitles);
    el("cfg-sponsorblock").checked = cfg.sponsorblock_enabled !== false;
    el("cfg-sb-categories").value = cfg.sponsorblock_categories || "sponsor";
    el("cfg-embed-chapters").checked = cfg.embed_chapters !== false;
    el("cfg-split-chapters").checked = Boolean(cfg.split_chapters);
    el("cfg-video-stream-qual").value = cfg.video_quality_stream || "1080";
    el("cfg-default-music-fmt").value = cfg.default_music_format || "audio_mp3";
    el("cfg-max-concurrent").value = String(cfg.max_concurrent || 1);
    el("cfg-theme").innerHTML = (state.themes || [])
      .map((t) => `<option value="${esc(t.id)}">${esc(t.label)}</option>`)
      .join("");
    el("cfg-theme").value = cfg.theme || "nothing-os";
    el("cfg-proxy").value = cfg.proxy || "auto";
    el("cfg-cookies-browser").value = cfg.cookies_browser || "none";
    el("cfg-cookies-file").value = cfg.cookies_file || "";
    el("cfg-po-token").value = cfg.po_token || "";
    el("proxy-test-status").textContent = "";
    el("cfg-auto-check-subs").checked = Boolean(cfg.auto_check_subscriptions);
    el("cfg-sub-interval").value = String(cfg.auto_check_interval_hours || 12);
    el("cfg-auto-dl-subs").checked = Boolean(cfg.auto_download_subscriptions);
    el("cfg-auto-update").checked = cfg.auto_update !== false;
    el("auto-engine").checked = Boolean(cfg.auto_engine);
    el("playlist-report").textContent = "";
    const videoFormats = el("cfg-default-video-fmt");
    for (const [id,label] of VIDEO_QUALS) {
      if (![...videoFormats.options].some(o=>o.value===id)) videoFormats.add(new Option(label,id));
    }
    videoFormats.value = cfg.video_formats?.[0] || "max";
    el("cfg-skip-duplicates").checked = cfg.skip_duplicates !== false;
    el("cfg-auto-fetch-lyrics").checked = cfg.auto_fetch_lyrics !== false;
    el("cfg-auto-mix-wave").checked = cfg.auto_mix_wave !== false;
    el("cfg-normalize-volume").checked = Boolean(cfg.normalize_volume);
    el("cfg-smart-folders").checked = Boolean(cfg.smart_folders);
    const xf = Number(cfg.crossfade_seconds || 0);
    el("cfg-crossfade-sec").value = String(xf);
    el("cfg-crossfade-val").textContent = xf > 0 ? `${xf} сек` : "Выкл";
    el("cfg-minimize-tray").checked = cfg.minimize_to_tray !== false;
    el("cfg-media-keys").checked = cfg.media_keys_enabled !== false;
    el("cfg-clipboard-watch").checked = cfg.clipboard_watch !== false;
    el("cfg-path-hint").textContent = `Конфиг: ${state.config_path}`;
    el("settings-backdrop").classList.remove("hidden");
  }

  // ── Event Wiring ───────────────────────────────────────────────────────

  function initStudio() {
    const modal=el("media-tools"), body=el("studio-body"), status=el("studio-status");
    let revision=0;
    const task=(operation,path="",other="",startMs=0,endMs=0)=>invoke("studio_task",{operation,path,other,startMs,endMs});
    const open=title=>{
      el("studio-title").textContent=title;
      body.replaceChildren(); status.textContent="";
      modal.showModal();
      return ++revision;
    };
    modal.onclose=()=>{revision++;};
    el("studio-close").onclick=()=>modal.close();
    el("btn-auto-tags").onclick=async e=>{
      const b=e.currentTarget, path=currentEditTrackPath;
      if (!path) return;
      b.disabled=true;b.textContent="Поиск…";
      try {
        const tags=await task("tags",path);
        if (path!==currentEditTrackPath) return;
        for(const field of ["title","artist","album","cover"]){
          const value=tags[field];
          if (value && (field!=="cover" || /^https:\/\//i.test(value))) document.getElementById("edit-track-"+field).value=value;
        }
        showToast("Проверьте найденные теги и сохраните их","info");
      } catch(err){showToast(String(err),"warning");}
      finally{b.disabled=false; b.textContent="Найти теги";}
    };
    document.addEventListener("click", async e=>{
      const path=e.target.closest("[data-video-tool]")?.dataset.videoTool;
      if (!path) return;
      const tr=state.video_library?.find(v=>v.path===path);
      if (!tr) return;
      const token=open(tr.title || tr.filename);
      body.innerHTML='<p class="muted-note">Обработка на этом компьютере. Оригинал сохранится.</p>'+
        '<button type="button" class="btn btn-primary" data-extract>Извлечь звук в музыку</button>'+
        '<label data-chapter-row hidden>Глава<select class="select-input"></select></label>'+
        '<div class="studio-row"><label>Начало, сек<input class="text-input" min="0" step="0.001" type="number" value="0"></label>'+
        '<label>Конец, сек<input class="text-input" type="number" min="0" step="0.001" value="30"></label></div>'+
        '<button type="button" class="btn btn-secondary" data-clip>Сохранить клип MP4</button>';
      const [from,to]=body.querySelectorAll("input");
      status.textContent="Читаю главы…";
      let duration=tr.duration_seconds || 0;
      const process=async audio=>{
        const start=Math.round(Number(from.value)*1000),end=Math.round(Number(to.value)*1000);
        if(!audio && (!from.value||!to.value||!Number.isSafeInteger(start)||!Number.isSafeInteger(end)||
          start<0||end<=start||duration>0 && end>duration*1000+500)){
          status.textContent="Проверьте начало и конец клипа";return;
        }
        body.querySelectorAll("button").forEach(b=>b.disabled=true);
        status.textContent="Сохраняю копию…";
        try {
          const result=await task(audio?"extract":"clip",path,"",audio?0:start,audio?0:end);
          if(revision===token) status.textContent="Готово · "+result.name;
          await call("refresh_libraries");
        } catch(err){if (revision===token) status.textContent=String(err);}
        finally{if(token===revision) body.querySelectorAll("button").forEach(b=>b.disabled=false);}
      };
      body.querySelector("[data-extract]").onclick=()=>process(true);
      body.querySelector("[data-clip]").onclick=()=>process(false);
      try {
        const info=await task("chapters",path);
        if (revision!==token) return;
        duration=Number(info.format?.duration)||duration;
        if (duration && to.value==="30") to.value=Math.min(30,duration).toFixed(3);
        const chapters=(info.chapters||[]).filter(c=>Number(c.end_time)>Number(c.start_time));
        if (chapters.length) {
          const menu=body.querySelector("select");
          menu.parentElement.hidden=false;
          menu.add(new Option("Произвольный клип",""));
          chapters.forEach((c,i)=>menu.add(new Option((i+1)+" · "+(c.tags?.title||"Глава"),String(i))));
          menu.onchange=()=>{
            const c=chapters[menu.value];
            if (c){from.value=Number(c.start_time).toFixed(3);to.value=Number(c.end_time).toFixed(3);}
          };
          from.oninput=to.oninput=()=>{menu.value="";};
        }
        if(status.textContent==="Читаю главы…") status.textContent=duration?"Длительность · "+duration.toFixed(1)+" сек":"";
      } catch(err){if(token===revision) status.textContent=String(err);}
    });
    el("btn-audio-duplicates").onclick=async()=>{
      const token=open("Дубликаты по звуку");
      const tracks=[...(state.music_library||[])].sort((a,b)=>b.size_bytes-a.size_bytes);
      const groups=new Map();
      body.innerHTML='<div class="muted-note">Сравниваем декодированный звук целиком. При объединении первая запись останется видимой и получит избранное и места в плейлистах. Оба файла сохранятся.</div>';
      if(Object.keys(state.config.merged_tracks||{}).length) {
        const show=document.createElement("button"); show.className="btn btn-secondary";
        show.textContent="Снова показать скрытые копии";
        show.onclick=async()=>{try{await task("show");await refreshState();modal.close();}catch(e){status.textContent=String(e);}};
        body.append(show);
      }
      let failed=0, matched=0;
      for (let i=0;i<tracks.length;i++){
        if(token!==revision)return;
        status.textContent="Сравнение · "+(i+1)+" / "+tracks.length;
        const t=tracks[i];
        let key;
        try{key=await task("hash",t.path);}catch(_){failed++;continue;}
        if (token!==revision) return;
        const retained=groups.get(key);
        if(!retained){groups.set(key,t);continue;}
        const row=document.createElement("div");row.className="copy-match";
        const text=document.createElement("p");text.textContent=retained.filename+"   ←   "+t.filename;
        const merge=document.createElement("button");merge.className="btn btn-secondary btn-mini";merge.textContent="Объединить";
        merge.onclick=async()=>{
          merge.disabled=true;
          try {await task("merge",retained.path,t.path);row.remove();matched--;await refreshState();if(token===revision)status.textContent="Записи объединены, файлы сохранены";}
          catch(e){if(token===revision){status.textContent=String(e);merge.disabled=false;}}
        };
        row.append(text,merge);body.append(row);matched++;
      }
      if(token===revision)status.textContent="Совпадений "+matched+" · пропущено "+failed;
    };
  }

  function initEvents() {
    initStudio();
    const automation=async(action,value)=>{await call("music_automation",{action,value});await refreshState();};
    el("btn-watch-music").onclick=()=>{
      const url=state.prompt.urls[0];
      const list=state.config.watched_music?.find(l=>l.url===url);
      return list?automation("remove",list.id):automation("add",url);
    };
    el("followed-music").onclick=e=>{if(e.target.dataset.unwatch) automation("remove",e.target.dataset.unwatch);};
    el("btn-sync-music").onclick=async e=>{
      const b=e.currentTarget;b.disabled=true;
      const report=el("playlist-report");
      report.textContent="Проверяю плейлисты…";
      try {
        report.textContent=await invoke("music_automation",{action:"sync",value:""});
        await refreshState();
      } catch(err) { report.textContent=String(err); }
      finally { b.disabled=false; }
    };
    el("section-btn-video").addEventListener("click", () => call("set_active_section", { section: "video" }));
    el("section-btn-music").addEventListener("click", () => call("set_active_section", { section: "music" }));

    document.querySelectorAll("[data-video-tab]").forEach((b) =>
      b.addEventListener("click", () => switchVideoTab(b.dataset.videoTab))
    );
    document.querySelectorAll("[data-vmode]").forEach((b) =>
      b.addEventListener("click", () => switchVideoDiscoverMode(b.dataset.vmode))
    );
    document.querySelectorAll("[data-music-tab]").forEach((b) =>
      b.addEventListener("click", () => switchMusicTab(b.dataset.musicTab))
    );
    document.querySelectorAll("[data-msource]").forEach((b) =>
      b.addEventListener("click", () => switchMusicSource(b.dataset.msource))
    );

    el("btn-open-video-top").addEventListener("click", () => call("open_folder", { kind: "video" }));
    el("btn-open-music-top").addEventListener("click", () => call("open_folder", { kind: "music" }));

    el("url-input").addEventListener("input", () => {
      const val = el("url-input").value;
      el("btn-clear-url").classList.toggle("hidden", !val);
      clearTimeout(previewTimer);
      previewTimer = setTimeout(() => invoke("schedule_preview", { rawText: val }).catch(() => {}), 280);
    });
    el("url-input").addEventListener("keydown", (e) => {
      if (e.key === "Enter") call("open_download_prompt", { rawText: el("url-input").value });
    });
    el("btn-clear-url").addEventListener("click", () => {
      clearTimeout(previewTimer);
      el("url-input").value = "";
      el("btn-clear-url").classList.add("hidden");
      invoke("schedule_preview", { rawText: "" }).catch(() => {});
    });
    el("btn-paste").addEventListener("click", async () => {
      try {
        const txt = await invoke("paste_clipboard");
        if (txt) {
          clearTimeout(previewTimer);
          el("url-input").value = txt;
          el("btn-clear-url").classList.remove("hidden");
          invoke("schedule_preview", { rawText: txt }).catch(() => {});
        }
      } catch (e) {
        showToast(String(e), "warning");
      }
    });
    el("btn-download").addEventListener("click", () =>
      call("open_download_prompt", { rawText: el("url-input").value })
    );
    document.addEventListener("click", e => {
      const b=e.target.closest("[data-continue-section]");
      if(b) call("retry_incomplete",{section:b.dataset.continueSection,itemId:b.dataset.continueId?Number(b.dataset.continueId):null,album:b.dataset.continueAlbum||null});
    });
    el("btn-cancel").addEventListener("click", () => call("cancel_all_downloads", { section: "video" }));
    el("btn-mcancel").addEventListener("click", () => call("cancel_all_downloads", { section: "music" }));
    el("btn-clear-queue").addEventListener("click", () => call("clear_finished", { section: "video" }));
    el("btn-mclear").addEventListener("click", () => call("clear_finished", { section: "music" }));
    el("btn-vtab-queue").addEventListener("click", () => switchQueueHistoryTab("video", "queue"));
    el("btn-vtab-history").addEventListener("click", () => switchQueueHistoryTab("video", "history"));
    el("btn-mtab-queue").addEventListener("click", () => switchQueueHistoryTab("music", "queue"));
    el("btn-mtab-history").addEventListener("click", () => switchQueueHistoryTab("music", "history"));
    el("video-history-filter").addEventListener("input", () => state && renderHistoryViews(state));
    el("music-history-filter").addEventListener("input", () => state && renderHistoryViews(state));
    el("btn-clear-vhistory").addEventListener("click", () => call("clear_download_history", { section: "video" }));
    el("btn-clear-mhistory").addEventListener("click", () => call("clear_download_history", { section: "music" }));

    const handleHistoryClick = (e) => {
      const rBtn = e.target.closest("[data-hist-retry]");
      if (rBtn) return void call("retry_history_download", { historyId: rBtn.dataset.histRetry });
      const dBtn = e.target.closest("[data-hist-del]");
      if (dBtn) return void call("remove_history_entry", { historyId: dBtn.dataset.histDel });
    };
    el("video-history-list").addEventListener("click", handleHistoryClick);
    el("music-history-list").addEventListener("click", handleHistoryClick);

    const switchLanTab = (tab) => {
      lanSyncTab = tab;
      el("tab-lan-send").classList.toggle("active", tab === "send");
      el("tab-lan-pull").classList.toggle("active", tab === "pull");
      el("lan-send-pane").classList.toggle("hidden", tab !== "send");
      el("lan-pull-pane").classList.toggle("hidden", tab !== "pull");
    };
    el("tab-lan-send").addEventListener("click", async () => {
      switchLanTab("send");
      if (!state?.lan_sync?.active && !lanSyncStarting) {
        lanSyncStarting = true;
        lanSyncError = "";
        if (state) renderLanSyncModal(state);
        try {
          const res = await invoke("start_lan_sync_selective", {
            includeVideos: Boolean(el("lan-send-videos")?.checked),
            playlistId: el("lan-send-playlist")?.value || null,
          });
          lanSyncStarting = false;
          if (res && typeof res === "object" && "config" in res) applyState(res);
        } catch (e) {
          lanSyncStarting = false;
          lanSyncError = String(e);
          if (state) renderLanSyncModal(state);
        }
      }
    });
    el("tab-lan-pull").addEventListener("click", () => switchLanTab("pull"));

    const openLanSyncDialog = async () => {
      switchLanTab("send");
      const isAlreadyActive = Boolean(state && state.lan_sync && state.lan_sync.active);
      if (!isAlreadyActive) {
        if (el("lan-send-videos")) el("lan-send-videos").checked = false;
        if (el("lan-send-playlist")) el("lan-send-playlist").value = "";
      }
      el("lan-sync-backdrop").classList.remove("hidden");
      if (isAlreadyActive) {
        lanSyncStarting = false;
        lanSyncError = "";
        if (state) renderLanSyncModal(state);
        return;
      }
      lanSyncStarting = true;
      lanSyncError = "";
      if (state) renderLanSyncModal(state);
      try {
        const res = await invoke("start_lan_sync_selective", {
          includeVideos: Boolean(el("lan-send-videos")?.checked),
          playlistId: el("lan-send-playlist")?.value || null,
        });
        lanSyncStarting = false;
        if (res && typeof res === "object" && "config" in res) applyState(res);
      } catch (e) {
        lanSyncStarting = false;
        lanSyncError = String(e);
        if (state) renderLanSyncModal(state);
      }
    };
    el("btn-lan-sync").addEventListener("click", openLanSyncDialog);
    el("btn-open-lan-sync-settings").addEventListener("click", openLanSyncDialog);
    el("lan-sync-close-x").addEventListener("click", () => el("lan-sync-backdrop").classList.add("hidden"));
    el("btn-lan-sync-close").addEventListener("click", () => el("lan-sync-backdrop").classList.add("hidden"));
    el("btn-lan-sync-refresh").addEventListener("click", async () => {
      if (!state?.lan_sync?.active) {
        lanSyncStarting = true;
        lanSyncError = "";
        if (state) renderLanSyncModal(state);
        try {
          const res = await invoke("start_lan_sync_selective", {
            includeVideos: Boolean(el("lan-send-videos")?.checked),
            playlistId: el("lan-send-playlist")?.value || null,
          });
          lanSyncStarting = false;
          if (res && typeof res === "object" && "config" in res) applyState(res);
        } catch (e) {
          lanSyncStarting = false;
          lanSyncError = String(e);
          if (state) renderLanSyncModal(state);
        }
        return;
      }
      await refreshState();
      if (state) renderLanSyncModal(state);
    });
    el("btn-lan-sync-stop").addEventListener("click", async () => {
      lanSyncStarting = false;
      lanSyncError = "";
      await call("stop_lan_sync");
      el("lan-sync-backdrop").classList.add("hidden");
    });

    el("btn-lan-apply-filter")?.addEventListener("click", async () => {
      lanSyncStarting = true;
      lanSyncError = "";
      if (state) renderLanSyncModal(state);
      try {
        const res = await invoke("start_lan_sync_selective", {
          includeVideos: Boolean(el("lan-send-videos")?.checked),
          playlistId: el("lan-send-playlist")?.value || null,
        });
        lanSyncStarting = false;
        if (res && typeof res === "object" && "config" in res) applyState(res);
      } catch (e) {
        lanSyncStarting = false;
        lanSyncError = String(e);
        if (state) renderLanSyncModal(state);
      }
    });

    const resetLanProbeSelection = () => {
      lanProbeSeq += 1;
      lanProbeManifest = null;
      lanSelectedPullIndices = new Set();
      el("lan-pull-checklist")?.classList.add("hidden");
      if (el("lan-pull-checklist")) el("lan-pull-checklist").innerHTML = "";
    };
    el("lan-pull-target")?.addEventListener("input", resetLanProbeSelection);
    el("lan-pull-pin")?.addEventListener("input", resetLanProbeSelection);

    el("lan-saved-peers")?.addEventListener("click", (e) => {
      const btn = e.target.closest("[data-lan-peer-target]");
      if (!btn) return;
      el("lan-pull-target").value = btn.dataset.lanPeerTarget || "";
      el("lan-pull-pin").value = btn.dataset.lanPeerPin || "";
      resetLanProbeSelection();
      el("lan-pull-status")?.classList.add("hidden");
    });

    el("btn-lan-pull-probe").addEventListener("click", async () => {
      const box = el("lan-pull-status");
      const chkBox = el("lan-pull-checklist");
      const myProbeSeq = ++lanProbeSeq;
      lanProbeManifest = null;
      lanSelectedPullIndices = new Set();
      if (chkBox) {
        chkBox.classList.add("hidden");
        chkBox.innerHTML = "";
      }
      box.classList.remove("hidden");
      box.textContent = "Подключаемся к телефону...";
      try {
        const m = await invoke("probe_phone_lan_sync", {
          target: el("lan-pull-target").value,
          pin: el("lan-pull-pin").value || null,
        });
        if (myProbeSeq !== lanProbeSeq) return;
        lanProbeManifest = m;
        const tracks = m.tracks || [];
        lanSelectedPullIndices = new Set(tracks.map((t) => t.index));
        const covCount = tracks.filter((t) => t.has_cover).length;
        const lrcCount = tracks.filter((t) => t.has_lrc).length;
        box.innerHTML = `<strong>${esc(m.host_name)}</strong> · Треков: <strong>${tracks.length}</strong> (обложек: ${covCount}, .lrc: ${lrcCount}) · Плейлистов: <strong>${(m.playlists || []).length}</strong>`;
        if (chkBox) {
          chkBox.classList.toggle("hidden", tracks.length === 0);
          chkBox.innerHTML = tracks
            .map((t) => `<label class="pl-row"><input type="checkbox" data-lan-pick="${t.index}" checked /><span>${esc(t.artist ? `${t.artist} — ${t.title}` : t.title)}</span><span class="spacer"></span><span class="muted-note">${t.has_cover ? "🖼 " : ""}${t.has_lrc ? "🎤 " : ""}${esc(t.format)}</span></label>`)
            .join("");
        }
      } catch (e) {
        if (myProbeSeq !== lanProbeSeq) return;
        lanProbeManifest = null;
        lanSelectedPullIndices = new Set();
        if (chkBox) {
          chkBox.classList.add("hidden");
          chkBox.innerHTML = "";
        }
        box.textContent = `Ошибка: ${e}`;
      }
    });
    el("lan-pull-checklist")?.addEventListener("change", (e) => {
      const cb = e.target.closest("[data-lan-pick]");
      if (!cb) return;
      const idx = Number(cb.dataset.lanPick);
      if (cb.checked) lanSelectedPullIndices.add(idx);
      else lanSelectedPullIndices.delete(idx);
    });
    el("btn-lan-pull-start").addEventListener("click", async () => {
      if (lanPullInFlight) return;
      lanPullInFlight = true;
      const btn = el("btn-lan-pull-start");
      const box = el("lan-pull-status");
      if (btn) btn.disabled = true;
      box.classList.remove("hidden");
      box.textContent = "Загружаем треки, обложки, .lrc и плейлисты с телефона...";
      try {
        const selectedArr = lanProbeManifest ? [...lanSelectedPullIndices] : null;
        const wantProfile = Boolean(el("lan-pull-profile").checked);
        const res = await invoke("pull_phone_lan_sync", {
          target: el("lan-pull-target").value,
          pin: el("lan-pull-pin").value || null,
          importProfile: wantProfile,
          selectedIndices: selectedArr,
          pullPlaylists: wantProfile,
        });
        if (res && typeof res === "object" && "config" in res) applyState(res);
        box.textContent = "✅ Синхронизация (треки, обложки, тексты, плейлисты) завершена!";
      } catch (e) {
        box.textContent = `Ошибка: ${e}`;
      } finally {
        lanPullInFlight = false;
        if (btn) btn.disabled = false;
      }
    });

    el("cfg-crossfade-sec").addEventListener("input", (e) => {
      const v = Number(e.target.value || 0);
      el("cfg-crossfade-val").textContent = v > 0 ? `${v} сек` : "Выкл";
    });
    el("btn-reorganize-music").addEventListener("click", () => {
      void call("reorganize_music_library_cmd");
    });
    el("btn-clip-download").addEventListener("click", () => {
      if (!pendingClipboardUrl) return;
      const clipUrl = pendingClipboardUrl;
      clipboardDismissedUrl = clipUrl;
      el("clipboard-banner").classList.add("hidden");
      const isSpotifyUrl = /(?:open\.spotify\.com|spotify\.link)/i.test(clipUrl);
      if (isSpotifyUrl) {
        void call("set_active_section", { section: "music" });
        switchMusicTab("search");
        el("music-search-input").value = clipUrl;
        el("btn-clear-msearch").classList.remove("hidden");
        void call("search_media", { query: clipUrl, mode: activeMusicSource });
      } else {
        if (state?.config?.active_section !== "music") {
          el("url-input").value = clipUrl;
          el("btn-clear-url").classList.remove("hidden");
        }
        void call("open_download_prompt", { rawText: clipUrl });
      }
    });
    el("btn-clip-dismiss").addEventListener("click", () => {
      clipboardDismissedUrl = pendingClipboardUrl;
      el("clipboard-banner").classList.add("hidden");
    });

    el("btn-export-profile").addEventListener("click", () => call("export_profile_backup"));
    el("btn-import-profile").addEventListener("click", async () => {
      const res = await call("import_profile_backup");
      if (res && !el("settings-backdrop").classList.contains("hidden")) {
        showSettingsModal();
      }
    });

    // Search Video + history + clear
    const renderHistory = () => {
      const box = el("search-history-box");
      const h = (state && state.config && state.config.recent_searches) || [];
      if (!historyOpen || !h.length) {
        box.classList.add("hidden");
        box.innerHTML = "";
        return;
      }
      box.classList.remove("hidden");
      box.innerHTML = `
        <div class="history-head">
          <span>Недавние запросы</span>
          <button id="btn-clear-hist" class="q-icon-btn" type="button">Очистить всё</button>
        </div>
        <div class="history-chips">
          ${h.map((q) => `<span class="history-chip"><button class="history-chip-text" data-hpick="${esc(q)}" type="button">${esc(q)}</button><button class="history-chip-del" data-hdel="${esc(q)}" type="button">✕</button></span>`).join("")}
        </div>
      `;
    };
    const runVideoSearch = () => {
      const q = el("search-input").value.trim();
      if (!q) return;
      historyOpen = false;
      renderHistory();
      if (activeVideoMode === "subscriptions") switchVideoDiscoverMode("youtube");
      else if (state?.channel?.open) {
        state.channel.open = false;
        renderVideoDiscover();
      }
      call("search_media", { query: q, mode: activeVideoMode });
    };
    el("search-input").addEventListener("focus", () => { historyOpen = true; renderHistory(); });
    el("search-input").addEventListener("input", () => {
      el("btn-clear-search").classList.toggle("hidden", !el("search-input").value);
    });
    el("btn-clear-search").addEventListener("click", () => {
      el("search-input").value = "";
      el("btn-clear-search").classList.add("hidden");
      el("search-input").focus();
    });
    el("search-history-box").addEventListener("click", async (e) => {
      if (e.target.id === "btn-clear-hist") {
        await call("clear_search_history");
        historyOpen = false;
        renderHistory();
        return;
      }
      const p = e.target.closest("[data-hpick]");
      if (p) {
        el("search-input").value = p.dataset.hpick;
        el("btn-clear-search").classList.remove("hidden");
        runVideoSearch();
        return;
      }
      const d = e.target.closest("[data-hdel]");
      if (d) {
        await call("remove_search_history", { query: d.dataset.hdel });
        await refreshState();
        renderHistory();
      }
    });
    el("btn-search-submit").addEventListener("click", runVideoSearch);
    document.addEventListener("click", (e) => {
      if (historyOpen && !e.target.closest("#search-input, #search-history-box")) {
        historyOpen = false;
        renderHistory();
      }
    });
    el("search-input").addEventListener("keydown", (e) => {
      if (e.key === "Enter") runVideoSearch();
    });
    el("btn-check-subs-top").addEventListener("click", () => call("check_subscriptions_now"));

    // Search Music (YT Music / SoundCloud / Spotify)
    const runMusicSearch = () => {
      const q = el("music-search-input").value.trim();
      if (!q) return;
      call("search_media", { query: q, mode: activeMusicSource });
    };
    el("music-search-input").addEventListener("input", () => {
      el("btn-clear-msearch").classList.toggle("hidden", !el("music-search-input").value);
    });
    el("btn-clear-msearch").addEventListener("click", () => {
      el("music-search-input").value = "";
      el("btn-clear-msearch").classList.add("hidden");
      el("music-search-input").focus();
    });
    el("btn-msearch-submit").addEventListener("click", runMusicSearch);
    el("music-search-input").addEventListener("keydown", (e) => {
      if (e.key === "Enter") runMusicSearch();
    });
    el("btn-music-paste").addEventListener("click", async () => {
      try {
        const txt = await invoke("paste_clipboard");
        if (txt) {
          el("music-search-input").value = txt;
          el("btn-clear-msearch").classList.remove("hidden");
          runMusicSearch();
        }
      } catch (e) {
        showToast(String(e), "warning");
      }
    });

    // Quick tags click handler (both Video & Music sections)
    document.addEventListener("click", (e) => {
      const tagBtn = e.target.closest("[data-qtag]");
      if (tagBtn) {
        const tag = tagBtn.dataset.qtag;
        if (state && state.config && state.config.active_section === "music") {
          el("music-search-input").value = tag;
          switchMusicTab("search");
          call("search_media", { query: tag, mode: activeMusicSource });
        } else {
          el("search-input").value = tag;
          switchVideoTab("discover");
          if (activeVideoMode === "subscriptions") switchVideoDiscoverMode("youtube");
          else if (state?.channel?.open) {
            state.channel.open = false;
            renderVideoDiscover();
          }
          call("search_media", { query: tag, mode: activeVideoMode });
        }
        return;
      }
      if (e.target.closest("[data-open-tags]")) {
        el("tags-backdrop").classList.remove("hidden");
        return;
      }
      const delTag = e.target.closest("[data-del-tag]");
      if (delTag && state) {
        const cur = state.config.custom_search_presets || [];
        call("save_custom_search_presets", { presets: cur.filter((x) => x !== delTag.dataset.delTag) });
      }
    });

    el("btn-tag-add").addEventListener("click", async () => {
      const val = el("tag-new-input").value.trim();
      if (!val || !state) return;
      await call("save_custom_search_presets", { presets: [...(state.config.custom_search_presets || []), val] });
      el("tag-new-input").value = "";
    });
    el("btn-tags-reset").addEventListener("click", () => call("reset_custom_search_presets"));
    el("tags-close-x").addEventListener("click", () => el("tags-backdrop").classList.add("hidden"));
    el("btn-tags-close").addEventListener("click", () => el("tags-backdrop").classList.add("hidden"));

    // Dynamic delegation for Video/Channel/Subs/Music cards
    el("workspace-video").addEventListener("click", (e) => {
      const chBtn = e.target.closest("[data-open-chan]");
      if (chBtn && state && state.search) {
        const c = state.search.channels[Number(chBtn.dataset.openChan)];
        if (c) {
          channelTab = "latest";
          call("open_channel_profile", { channel: c });
        }
        return;
      }
      if (e.target.id === "btn-ch-back") return void call("close_channel_profile");
      if (e.target.id === "btn-ch-sub" && state && state.channel && state.channel.profile) {
        return void call("toggle_subscribe", { profile: state.channel.profile });
      }
      const chTabBtn = e.target.closest("[data-ch-tab]");
      if (chTabBtn) {
        channelTab = chTabBtn.dataset.chTab;
        if (channelTab === "popular" && !(state.channel.popular_videos || []).length) {
          call("load_channel_popular");
        }
        renderVideoDiscover();
        return;
      }
      const subOpen = e.target.closest("[data-open-sub]");
      if (subOpen) {
        const c = (state.config.subscribed_channels || []).find((x) => x.channel_id === subOpen.dataset.openSub);
        if (c) {
          channelTab = "latest";
          call("open_channel_profile", { channel: { ...c, description: "" } });
        }
        return;
      }
      const subAuto = e.target.closest("[data-sub-autodl]");
      if (subAuto) return void call("toggle_channel_auto_download", { channelId: subAuto.dataset.subAutodl });

      const vplay = e.target.closest("[data-vplay]");
      if (vplay) {
        return void call("open_online_player", {
          url: vplay.dataset.vplay,
          title: vplay.dataset.vtitle || "Видео",
          artist: vplay.dataset.vartist || "",
          thumbnailUrl: vplay.dataset.vthumb || null,
          subtitleUrls: null,
          isLocalFile: false,
        });
      }
      const vlocal = e.target.closest("[data-vlocal]");
      if (vlocal) {
        let subs = [];
        try { subs = JSON.parse(vlocal.dataset.vsubs || "[]"); } catch (_) {}
        return void call("open_online_player", {
          url: vlocal.dataset.vlocal,
          title: vlocal.dataset.vtitle || "Видео",
          artist: vlocal.dataset.vartist || "",
          thumbnailUrl: null,
          subtitleUrls: subs,
          isLocalFile: true,
        });
      }
      const vdl = e.target.closest("[data-vdl]");
      if (vdl) return void call("open_download_prompt", { rawText: vdl.dataset.vdl });
      const delLib = e.target.closest("[data-del-lib]");
      if (delLib) return void call("delete_library_file", {
        path: delLib.dataset.delLib,
        expectedIdentity: delLib.dataset.delId || null,
      });
    });

    el("video-lib-filter").addEventListener("input", () => state && renderVideoLibrary(state));
    el("btn-refresh-vlib").addEventListener("click", () => call("refresh_libraries"));

    // Potok (Beta) Launcher & Moods
    document.querySelectorAll("[data-potok-mood]").forEach((b) =>
      b.addEventListener("click", () => {
        potokMood = b.dataset.potokMood || "all";
        document.querySelectorAll("[data-potok-mood]").forEach((x) => x.classList.toggle("active", x === b));
      })
    );
    el("btn-launch-potok")?.addEventListener("click", async () => {
      const mySeq = playReqSeq;
      const seed = musicQueue[musicIdx] || null;
      const waveRes = await fetchAndAppendWave(seed, true, true);
      if (mySeq !== playReqSeq) return;
      if (waveRes && waveRes.added > 0 && waveRes.firstAddedIdx >= 0 && waveRes.firstAddedIdx < musicQueue.length) {
        void playMusicTrackAt(waveRes.firstAddedIdx);
      }
    });

    // Music Workspace clicks (Artists, Albums, Source Probe, Tracks, Library)
    el("workspace-music").addEventListener("click", (e) => {
      if (e.target.id === "btn-sp-download-all" && state && state.search && state.search.spotify_collection) {
        return void call("enqueue_music_batch", {
          tracks: state.search.spotify_collection.tracks,
          format: state.config?.default_music_format || "audio_mp3",
        });
      }
      if (e.target.id === "btn-discography") return void discography();
      if (e.target.id === "btn-ma-back") return void call("close_music_artist");
      if (e.target.id === "btn-ma-album-back") return void call("close_music_album");
      const maTabBtn = e.target.closest("[data-ma-tab]");
      if (maTabBtn && state) {
        musicArtistTab = maTabBtn.dataset.maTab;
        renderMusicSearch(state);
        return;
      }
      const playAllScope = e.target.closest("#btn-ma-play-all");
      if (playAllScope) {
        const list = (window.__musicTrackScopes && window.__musicTrackScopes[playAllScope.dataset.playScope]) || [];
        if (list.length) return void playMusicTrackAt(0, list.map((t) => ({ ...t, is_local: false })));
      }
      if (e.target.id === "btn-malbum-dl-all") {
        const list = (window.__musicTrackScopes && window.__musicTrackScopes.album) || [];
        if (list.length) {
          return void call("enqueue_music_batch", {
            tracks: list,
            format: state?.config?.default_music_format || "audio_mp3",
          });
        }
      }
      const openArt = e.target.closest("[data-open-martist]");
      if (openArt) {
        const artistList = (state?.search?.music_artists && state.search.music_artists.length)
          ? state.search.music_artists
          : (window.__musicArtistScope || []);
        const a = artistList[Number(openArt.dataset.openMartist)];
        if (a) {
          musicArtistTab = "popular";
          call("open_music_artist", { artist: a });
        }
        return;
      }
      const openAlb = e.target.closest("[data-open-malbum]");
      if (openAlb) {
        const scope = openAlb.dataset.malbumScope || "search";
        const alb = ((window.__musicAlbumScopes && window.__musicAlbumScopes[scope]) || [])[Number(openAlb.dataset.openMalbum)];
        if (alb) call("open_music_album", { album: alb });
        return;
      }
      const mdl = e.target.closest("[data-mdl]");
      if (mdl) {
        const scope = mdl.dataset.mscope || "search";
        const tr = ((window.__musicTrackScopes && window.__musicTrackScopes[scope]) || [])[Number(mdl.dataset.mdl)];
        if (tr) return void call("probe_music_sources", { track: tr });
      }
      const mfav = e.target.closest("[data-mfav]");
      if (mfav) {
        const scope = mfav.dataset.mscope || "search";
        const list = (window.__musicTrackScopes && window.__musicTrackScopes[scope]) || [];
        const t = list[Number(mfav.dataset.mfav)];
        if (t) {
          void call("toggle_online_favorite", {
            track: {
              id: t.id || "",
              title: t.title || "Без названия",
              artist: t.artist || "",
              album: t.album || "",
              url: t.url || "",
              thumbnail_url: t.thumbnail_url || null,
              duration_seconds: Number(t.duration_seconds || 0),
              duration_label: t.duration_label || "",
              source: t.source || "ytmusic",
            },
          });
        }
        return;
      }
      const mpl = e.target.closest("[data-mpl]");
      if (mpl) {
        const scope = mpl.dataset.mscope || "search";
        const list = (window.__musicTrackScopes && window.__musicTrackScopes[scope]) || [];
        const t = list[Number(mpl.dataset.mpl)];
        if (t) {
          currentPlPickTrackPath = null;
          currentPlPickOnlineTrack = {
            id: t.id || "",
            title: t.title || "Без названия",
            artist: t.artist || "",
            album: t.album || "",
            url: t.url || "",
            thumbnail_url: t.thumbnail_url || null,
            duration_seconds: Number(t.duration_seconds || 0),
            duration_label: t.duration_label || "",
            source: t.source || "ytmusic",
          };
          renderPlaylistPicker();
          el("pl-pick-backdrop").classList.remove("hidden");
        }
        return;
      }
      const mplay = e.target.closest("[data-mplay]");
      if (mplay) {
        const scope = mplay.dataset.mscope || "search";
        const list = (window.__musicTrackScopes && window.__musicTrackScopes[scope]) || (state?.search?.videos || []);
        const clickedIdx = Number(mplay.dataset.mplay);
        if (scope === "libOnline") {
          const locals = (window.__visibleLibTracks || []).map((t) => ({ ...t, is_local: !t.is_online, source: t.is_online ? (t.source || "ytmusic") : "local" }));
          const onlines = list.map((t) => ({ ...t, is_local: false }));
          return void playMusicTrackAt(locals.length + clickedIdx, [...locals, ...onlines]);
        }
        const q = list.map((t) => ({ ...t, is_local: false }));
        return void playMusicTrackAt(clickedIdx, q);
      }
      const mnext = e.target.closest("[data-mnext]");
      if (mnext) {
        const scope = mnext.dataset.mscope || "search";
        const list = (window.__musicTrackScopes && window.__musicTrackScopes[scope]) || [];
        const t = list[Number(mnext.dataset.mnext)];
        if (t) insertPlayNextTrack({ ...t, is_local: false });
        return;
      }
      const mqueue = e.target.closest("[data-mqueue]");
      if (mqueue) {
        const scope = mqueue.dataset.mscope || "search";
        const list = (window.__musicTrackScopes && window.__musicTrackScopes[scope]) || [];
        const t = list[Number(mqueue.dataset.mqueue)];
        if (t) enqueueTrackEnd({ ...t, is_local: false });
        return;
      }
      const libplay = e.target.closest("[data-libplay]");
      if (libplay && window.__visibleLibTracks) {
        const locals = window.__visibleLibTracks.map((t) => ({ ...t, is_local: !t.is_online, source: t.is_online ? (t.source || "ytmusic") : "local" }));
        const onlines = ((activeLibFilter === "favorites" || (activeLibFilter === "playlists" && openPlaylistId)) && window.__musicTrackScopes && window.__musicTrackScopes.libOnline)
          ? window.__musicTrackScopes.libOnline.map((t) => ({ ...t, is_local: false }))
          : [];
        return void playMusicTrackAt(Number(libplay.dataset.libplay), [...locals, ...onlines]);
      }
      const libnext = e.target.closest("[data-libnext]");
      if (libnext && window.__visibleLibTracks) {
        const t = window.__visibleLibTracks[Number(libnext.dataset.libnext)];
        if (t) insertPlayNextTrack({ ...t, is_local: !t.is_online, source: t.is_online ? (t.source || "ytmusic") : "local" });
        return;
      }
      const libqueue = e.target.closest("[data-libqueue]");
      if (libqueue && window.__visibleLibTracks) {
        const t = window.__visibleLibTracks[Number(libqueue.dataset.libqueue)];
        if (t) enqueueTrackEnd({ ...t, is_local: !t.is_online, source: t.is_online ? (t.source || "ytmusic") : "local" });
        return;
      }
      const libfav = e.target.closest("[data-libfav]");
      if (libfav) return void call("toggle_music_favorite", { path: libfav.dataset.libfav });
      const liblyrics = e.target.closest("[data-liblyrics]");
      if (liblyrics && state) {
        const tr = (state.music_library || []).find((x) => normPathKey(x.path) === normPathKey(liblyrics.dataset.liblyrics));
        if (tr) void openLyricsForTrack(tr, false);
        return;
      }
      const delLib = e.target.closest("[data-del-lib]");
      if (delLib) return void call("delete_library_file", {
        path: delLib.dataset.delLib,
        expectedIdentity: delLib.dataset.delId || null,
      });

      const libedit = e.target.closest("[data-libedit]");
      if (libedit && state) {
        const tr = (state.music_library || []).find((x) => normPathKey(x.path) === normPathKey(libedit.dataset.libedit));
        if (tr) {
          currentEditIdentity = tr.file_identity || null;
          currentEditTrackPath = tr.path;
          el("edit-track-title").value = tr.title || "";
          el("edit-track-artist").value = tr.artist || "";
          el("edit-track-album").value = tr.album || "";
          el("edit-track-genre").value = tr.genre || "";
          el("edit-track-year").value = tr.year || "";
          el("edit-track-num").value = tr.track_number ? String(tr.track_number) : "";
          el("edit-track-cover").value = "";
          el("edit-track-backdrop").classList.remove("hidden");
        }
        return;
      }

      const libpl = e.target.closest("[data-libpl]");
      if (libpl && state) {
        currentPlPickOnlineTrack = null;
        currentPlPickTrackPath = libpl.dataset.libpl;
        currentPickIdentity = state.music_library.find(t => normPathKey(t.path) === normPathKey(currentPlPickTrackPath))?.file_identity || null;
        renderPlaylistPicker();
        el("pl-pick-backdrop").classList.remove("hidden");
        return;
      }
      const plMove = e.target.closest("[data-plmove]");
      if (plMove) {
        const [pid, fromS, toS] = plMove.dataset.plmove.split(":");
        return void call("reorder_playlist_track", {
          playlistId: pid,
          fromIdx: Number(fromS),
          toIdx: Number(toS),
        });
      }
      const renPl = e.target.closest("[data-ren-pl]");
      if (renPl && state) {
        const curPl = (state.config.music_playlists || []).find((p) => p.id === renPl.dataset.renPl);
        const nextName = prompt("Новое название плейлиста:", curPl ? curPl.name : "");
        if (nextName && nextName.trim()) {
          return void call("rename_playlist", { playlistId: renPl.dataset.renPl, name: nextName.trim() });
        }
        return;
      }
      const expM3u = e.target.closest("[data-exp-m3u]");
      if (expM3u) return void call("export_m3u_playlist_cmd", { playlistId: expM3u.dataset.expM3u });
      if (e.target.id === "btn-clear-stats") return void call("clear_play_stats");
      const openPl = e.target.closest("[data-open-pl]");
      if (openPl) {
        openPlaylistId = openPl.dataset.openPl;
        renderMusicLibrary(state);
        return;
      }
      const delPl = e.target.closest("[data-del-pl]");
      if (delPl) return void call("delete_playlist", { playlistId: delPl.dataset.delPl });
      if (e.target.id === "btn-back-playlists") {
        openPlaylistId = null;
        renderMusicLibrary(state);
      }
    });

    document.querySelectorAll("[data-lfilter]").forEach((b) =>
      b.addEventListener("click", () => {
        activeLibFilter = b.dataset.lfilter;
        openPlaylistId = null;
        document.querySelectorAll("[data-lfilter]").forEach((x) => x.classList.toggle("active", x.dataset.lfilter === activeLibFilter));
        state && renderMusicLibrary(state);
      })
    );
    el("music-lib-filter").addEventListener("input", () => state && renderMusicLibrary(state));
    el("music-lib-sort").addEventListener("change", () => state && renderMusicLibrary(state));
    el("btn-refresh-mlib").addEventListener("click", () => call("refresh_libraries"));
    el("btn-play-all-lib").addEventListener("click", () => {
      const locals = (window.__visibleLibTracks || []).map((t) => ({ ...t, is_local: !t.is_online, source: t.is_online ? (t.source || "ytmusic") : "local" }));
      const onlines = ((window.__musicTrackScopes && window.__musicTrackScopes.libOnline) || []).map((t) => ({ ...t, is_local: false }));
      const all = [...locals, ...onlines];
      if (all.length) {
        playMusicTrackAt(0, all);
      }
    });
    el("btn-new-playlist").addEventListener("click", () => {
      const name = prompt("Название нового плейлиста:");
      if (name) call("create_playlist", { name });
    });
    el("btn-import-m3u")?.addEventListener("click", () => call("import_m3u_playlist_cmd", { filePath: null }));

    // Edit track tags modal & Playlist picker
    el("edit-track-close-x").addEventListener("click", () => el("edit-track-backdrop").classList.add("hidden"));
    el("btn-edit-track-cancel").addEventListener("click", () => el("edit-track-backdrop").classList.add("hidden"));
    el("btn-edit-pick-cover")?.addEventListener("click", async () => {
      const p = await call("pick_image_file");
      if (p) el("edit-track-cover").value = p;
    });
    el("btn-edit-track-save").addEventListener("click", async () => {
      if (!currentEditTrackPath) return showToast("Трек недоступен. Откройте редактор заново.", "warning");
      const saveBtn = el("btn-edit-track-save");
      if (saveBtn?.disabled) return;
      const covRaw = (el("edit-track-cover")?.value || "").trim();
      const yrRaw = Math.trunc(Number(el("edit-track-year")?.value || 0));
      const numRaw = Math.trunc(Number(el("edit-track-num")?.value || 0));
      const isHttpCover = /^https?:\/\//i.test(covRaw);
      const validYear = Number.isFinite(yrRaw) && yrRaw >= 1000 && yrRaw <= 2099 ? yrRaw : null;
      const validNum = Number.isFinite(numRaw) && numRaw >= 1 && numRaw <= 9999 ? numRaw : null;
      if (saveBtn) saveBtn.disabled = true;
      try {
        const res = await call("edit_track_tags", {
          path: currentEditTrackPath, expectedIdentity: currentEditIdentity,
          title: el("edit-track-title").value,
          artist: el("edit-track-artist").value,
          album: el("edit-track-album").value,
          year: validYear,
          genre: (el("edit-track-genre")?.value || "").trim() || null,
          trackNumber: validNum,
          coverUrl: isHttpCover ? covRaw : null,
          coverLocalPath: covRaw && !isHttpCover ? covRaw : null,
        });
        if (res) {
          el("edit-track-backdrop").classList.add("hidden");
          const activeTr = musicQueue[musicIdx];
          if (covRaw && activeTr && activeTr.path && normPathKey(activeTr.path) === normPathKey(currentEditTrackPath)) {
            const baseCov = activeTr.cover_url || el("mp-cover").src || "";
            if (baseCov && !baseCov.startsWith("data:")) {
              const sep = baseCov.includes("?") ? "&" : "?";
              const cleanBase = baseCov.replace(/([?&])v=\d+(&|$)/, "$1").replace(/[?&]$/, "");
              el("mp-cover").src = `${cleanBase}${cleanBase.includes("?") ? "&" : sep}v=${Date.now()}`;
            }
          }
        }
      } finally {
        if (saveBtn) saveBtn.disabled = false;
      }
    });

    el("pl-pick-close-x").addEventListener("click", () => el("pl-pick-backdrop").classList.add("hidden"));
    el("btn-pl-quick-create").addEventListener("click", async () => {
      const name = el("pl-quick-create-input").value.trim();
      if (!name) return;
      const oldIds = new Set(((state?.config?.music_playlists) || []).map((p) => p.id));
      const st = await call("create_playlist", { name });
      el("pl-quick-create-input").value = "";
      if (st) {
        const pls = st.config.music_playlists || [];
        const pl = pls.find((p) => !oldIds.has(p.id) && p.name === name) || pls.find((p) => p.name === name);
        if (pl) {
          if (currentPlPickTrackPath) {
            await call("toggle_track_in_playlist", { playlistId: pl.id, trackPath: currentPlPickTrackPath, expectedIdentity: currentPickIdentity });
          } else if (currentPlPickOnlineTrack) {
            await call("toggle_online_track_in_playlist", { playlistId: pl.id, track: currentPlPickOnlineTrack });
          }
        }
      }
      renderPlaylistPicker();
    });

    // Mini-Player Controls (Dual Deck for Crossfade 2.3 + Wave 2.2 + Queue 2.1 + Compact 3.3)
    const decks = [el("music-audio-el"), el("music-audio-xfade")].filter(Boolean);
    el("mp-play").addEventListener("click", () => {
      ensureAudioGraph();
      if (audioCtx && audioCtx.state === "suspended") {
        audioCtx.resume().catch(() => {});
      }
      const aud = curAudio();
      if (!aud.src) {
        if (musicQueue.length && musicIdx >= 0) playMusicTrackAt(musicIdx, null, false);
        return;
      }
      if (aud.paused) {
        aud.play().catch((e) => {
          showToast(`Переподключение трека: ${e}`, "warning");
          if (musicIdx >= 0 && musicQueue[musicIdx]) {
            if (!musicQueue[musicIdx].is_local) {
              musicQueue[musicIdx].stream_url = null;
            }
            playMusicTrackAt(musicIdx, null, false);
          }
        });
      } else {
        playReqSeq += 1;
        stopCrossfadeTransition();
        aud.pause();
      }
    });
    for (const deck of decks) {
      deck.addEventListener("play", () => {
        if (deck !== curAudio()) return;
        el("mp-play").textContent = "⏸";
        startVisualizerLoop();
        syncSmtcNow(true);
      });
      deck.addEventListener("pause", () => {
        if (deck !== curAudio()) return;
        el("mp-play").textContent = "▶";
        syncSmtcNow(false);
      });
      let consecutiveInstantEnds = 0;
      let lastEndedAtMs = 0;
      deck.addEventListener("ended", () => {
        if (deck !== curAudio()) return;
        syncSmtcNow(false);
        const nowMs = Date.now();
        if ((deck.duration || 0) < 1.0 && nowMs - lastEndedAtMs < 1200) {
          consecutiveInstantEnds += 1;
        } else {
          consecutiveInstantEnds = 0;
        }
        lastEndedAtMs = nowMs;
        if (consecutiveInstantEnds >= 3) {
          el("mp-play").textContent = "▶";
          return;
        }
        void playNextMusic(true);
      });
      deck.addEventListener("error", () => {
        if (deck !== curAudio() || !deck.src) return;
        const curTr = musicIdx >= 0 ? musicQueue[musicIdx] : null;
        if (curTr && curTr.is_local && state?.music_library) {
          reconcileLocalQueueWithLibrary(state.music_library, state?.last_moved_paths || null, state?.last_moved_records || null);
          const refreshed = musicIdx >= 0 ? musicQueue[musicIdx] : null;
          if (refreshed && refreshed.stream_url && refreshed.stream_url !== deck.src) {
            applyDeckSrcPreservingState(deck, refreshed.stream_url);
            return;
          }
        }
        el("mp-play").textContent = "▶";
        el("mp-artist").textContent = "Ошибка воспроизведения потока";
        syncSmtcNow(false);
        if (curTr && !curTr.is_local) {
          curTr.stream_url = null;
        }
      });
      deck.addEventListener("timeupdate", () => {
        if (deck !== curAudio()) return;
        if (!el("lyrics-editor-pane").classList.contains("hidden")) {
          el("lyrics-sync-curtime").textContent = formatLrcTimestamp(deck.currentTime || 0).slice(1, -1);
        }
        if (!deck.duration) return;
        if (!musicSeekDragging) {
          el("mp-cur-time").textContent = fmtTime(deck.currentTime);
          el("mp-dur-time").textContent = fmtTime(deck.duration);
          el("mp-seek").value = String(Math.round((deck.currentTime / deck.duration) * 1000));
        }
        updateSyncedLyricHighlight(deck.currentTime);

        const remaining = deck.duration - deck.currentTime;
        const xfSec = Number(state?.config?.crossfade_seconds || 0);
        const curTr = musicQueue[musicIdx];
        if (curTr && deck.currentTime >= 10 && !deck.paused) {
          const sKey = curTr.path || curTr.url || curTr.id || curTr.title || "";
          if (sKey && currentTrackStatSentKey !== sKey) {
            currentTrackStatSentKey = sKey;
            const addS = Math.min(300, Math.round(deck.duration || 120));
            invoke("record_play_stat", {
              key: sKey,
              title: curTr.title || "Трек",
              artist: curTr.artist || "",
              addedSeconds: addS,
              incrementPlay: true,
            }).catch(() => {});
          }
        }
        const needWaveTail =
          musicIdx + 1 >= musicQueue.length ||
          (musicShuffle && shufflePlayedIndices.size >= musicQueue.length);
        if (
          remaining <= Math.max(8, xfSec + 6) &&
          remaining > 0.5 &&
          needWaveTail &&
          musicRepeat === "off" &&
          isWaveEnabled() &&
          wavePrefetchedForIdx !== musicIdx
        ) {
          wavePrefetchedForIdx = musicIdx;
          void fetchAndAppendWave(musicQueue[musicIdx], false, false);
        }

        if (xfSec === 0 && remaining <= 6.5 && remaining > 0.4 && gaplessPreloadedForIdx !== musicIdx) {
          gaplessPreloadedForIdx = musicIdx;
          const nxt = pickNextQueueIdx({ ignoreRepeatOne: false, peek: true });
          if (nxt >= 0 && nxt !== musicIdx && musicQueue[nxt] && !musicQueue[nxt].stream_url) {
            void resolveTrackStreamUrl(musicQueue[nxt]).catch(() => {});
          }
        }

        if (
          xfSec > 0 &&
          !crossfadeTimer &&
          deck.duration > xfSec + 4 &&
          !deck.paused &&
          musicRepeat !== "one" &&
          crossfadeArmedForIdx !== musicIdx &&
          remaining <= xfSec &&
          remaining > 0.3
        ) {
          const nextIdx = pickNextQueueIdx({ ignoreRepeatOne: false, peek: true });
          if (nextIdx >= 0 && nextIdx !== musicIdx) {
            crossfadeArmedForIdx = musicIdx;
            void startCrossfadeToIndex(nextIdx, xfSec);
          }
        }

        const now = Date.now();
        if (now - lastSmtcSyncMs >= 1000) {
          lastSmtcSyncMs = now;
          syncSmtcNow(!deck.paused);
        }
      });
    }
    el("mp-seek").addEventListener("input", () => {
      musicSeekDragging = true;
      const aud = curAudio();
      if (aud.duration) el("mp-cur-time").textContent = fmtTime((el("mp-seek").value / 1000) * aud.duration);
    });
    const releaseMusicSeekDrag = () => { musicSeekDragging = false; };
    el("mp-seek").addEventListener("pointerup", releaseMusicSeekDrag);
    el("mp-seek").addEventListener("pointercancel", releaseMusicSeekDrag);
    el("mp-seek").addEventListener("blur", releaseMusicSeekDrag);
    el("mp-seek").addEventListener("change", () => {
      musicSeekDragging = false;
      stopCrossfadeTransition();
      crossfadeArmedForIdx = -1;
      const aud = curAudio();
      if (aud.duration) aud.currentTime = (el("mp-seek").value / 1000) * aud.duration;
    });
    el("mp-prev").addEventListener("click", playPrevMusic);
    el("mp-next").addEventListener("click", () => void playNextMusic(false));
    el("mp-shuffle").addEventListener("click", () => {
      musicShuffle = !musicShuffle;
      pendingShuffledNextIdx = -1;
      updateMiniTransportState();
    });
    el("mp-repeat").addEventListener("click", () => {
      musicRepeat = musicRepeat === "off" ? "all" : musicRepeat === "all" ? "one" : "off";
      updateMiniTransportState();
    });
    el("mp-wave-btn").addEventListener("click", async () => {
      const nextVal = !isWaveEnabled();
      await call("save_settings", { payload: { auto_mix_wave: nextVal } });
      updateMiniTransportState();
      showToast(nextVal ? "🌊 Поток (Beta) включён" : "Поток (Beta) выключен", "info");
    });
    const toggleCompactMode = async (forceOff = false) => {
      compactMiniMode = forceOff ? false : !compactMiniMode;
      if (compactMiniMode) {
        setLyricsEditorMode(false);
        if (state?.prompt?.open) void call("close_prompt");
        if (state?.music_probe?.open) void call("close_music_probe");
        if (state?.player?.open) void call("close_online_player");
        [
          "eq-backdrop", "lyrics-backdrop", "upnext-backdrop", "settings-backdrop",
          "lan-sync-backdrop", "player-backdrop", "edit-track-backdrop", "pl-pick-backdrop",
          "tags-backdrop", "music-probe-backdrop", "prompt-backdrop", "update-prompt-backdrop",
        ].forEach((id) => el(id)?.classList.add("hidden"));
      }
      document.body.classList.toggle("compact-mini-mode", compactMiniMode);
      el("mp-compact-btn").textContent = compactMiniMode ? "🗖" : "🗕";
      el("mp-compact-btn").title = compactMiniMode ? "Вернуть полное окно" : "Компактный мини-плеер поверх окон";
      try {
        await invoke("set_compact_mini_mode", { compact: compactMiniMode });
      } catch (_) {}
      if (!compactMiniMode) {
        const aud = curAudio();
        if (aud && !aud.paused) startVisualizerLoop();
        if (state) renderUpdatesStatus(state);
      }
    };
    const ensureExpandedWindow = async () => {
      if (compactMiniMode) await toggleCompactMode(true);
    };
    el("mp-queue-btn").addEventListener("click", async () => {
      await ensureExpandedWindow();
      renderUpNextModal();
      el("upnext-backdrop").classList.remove("hidden");
    });
    el("upnext-close-x").addEventListener("click", () => el("upnext-backdrop").classList.add("hidden"));
    el("btn-upnext-wave").addEventListener("click", async () => {
      const seed = musicQueue[musicIdx] || musicQueue[musicQueue.length - 1] || null;
      await fetchAndAppendWave(seed, true, !seed);
      renderUpNextModal();
    });
    el("btn-upnext-clear-tail").addEventListener("click", () => {
      if (musicIdx >= 0 && musicIdx + 1 < musicQueue.length) {
        musicQueue.length = musicIdx + 1;
        musicHistory = musicHistory.filter((h) => h >= 0 && h < musicQueue.length);
        shufflePlayedIndices = new Set(
          [...shufflePlayedIndices].filter((idx) => idx >= 0 && idx < musicQueue.length)
        );
        pendingShuffledNextIdx = -1;
        crossfadeReqSeq += 1;
        crossfadeArmedForIdx = -1;
        wavePrefetchedForIdx = -1;
        gaplessPreloadedForIdx = -1;
        updateMiniTransportState();
        showToast("Следующие треки удалены из очереди", "info");
      }
    });
    el("upnext-list").addEventListener("click", (e) => {
      const pBtn = e.target.closest("[data-qplay]");
      if (pBtn) return void playMusicTrackAt(Number(pBtn.dataset.qplay));
      const mBtn = e.target.closest("[data-qmove]");
      if (mBtn) {
        const [fromStr, deltaStr] = mBtn.dataset.qmove.split(":");
        const from = Number(fromStr);
        const to = from + Number(deltaStr);
        if (to >= 0 && to < musicQueue.length) {
          const tmp = musicQueue[from];
          musicQueue[from] = musicQueue[to];
          musicQueue[to] = tmp;
          if (musicIdx === from) musicIdx = to;
          else if (musicIdx === to) musicIdx = from;
          musicHistory = musicHistory.map((h) => (h === from ? to : h === to ? from : h));
          if (shufflePlayedIndices.has(from) !== shufflePlayedIndices.has(to)) {
            const hadFrom = shufflePlayedIndices.has(from);
            if (hadFrom) {
              shufflePlayedIndices.delete(from);
              shufflePlayedIndices.add(to);
            } else {
              shufflePlayedIndices.delete(to);
              shufflePlayedIndices.add(from);
            }
          }
          pendingShuffledNextIdx = -1;
          crossfadeReqSeq += 1;
          crossfadeArmedForIdx = -1;
          wavePrefetchedForIdx = -1;
          gaplessPreloadedForIdx = -1;
          updateMiniTransportState();
        }
        return;
      }
      const rBtn = e.target.closest("[data-qrem]");
      if (rBtn) {
        const i = Number(rBtn.dataset.qrem);
        if (i < 0 || i >= musicQueue.length) return;
        musicQueue.splice(i, 1);
        musicHistory = musicHistory
          .filter((h) => h !== i)
          .map((h) => (h > i ? h - 1 : h));
        const nextShuf = new Set();
        for (const idx of shufflePlayedIndices) {
          if (idx < i) nextShuf.add(idx);
          else if (idx > i) nextShuf.add(idx - 1);
        }
        shufflePlayedIndices = nextShuf;
        pendingShuffledNextIdx = -1;
        crossfadeReqSeq += 1;
        crossfadeArmedForIdx = -1;
        wavePrefetchedForIdx = -1;
        gaplessPreloadedForIdx = -1;
        if (musicQueue.length === 0) {
          playReqSeq += 1;
          stopCrossfadeTransition();
          const aud = curAudio();
          aud.pause();
          aud.removeAttribute("src");
          aud.load();
          musicIdx = -1;
          syncSmtcNow(false);
          resetMiniPlayerUi();
          if (state) {
            renderMusicSearch(state);
            renderMusicLibrary(state);
          }
        } else if (i < musicIdx) {
          musicIdx -= 1;
        } else if (i === musicIdx) {
          const targetIdx = Math.min(musicIdx, musicQueue.length - 1);
          void playMusicTrackAt(targetIdx, null, false);
        }
        updateMiniTransportState();
      }
    });
    el("mp-compact-btn").addEventListener("click", () => void toggleCompactMode());
    el("music-miniplayer").addEventListener("dblclick", (e) => {
      if (compactMiniMode && !e.target.closest("button, input, select")) void toggleCompactMode();
    });
    updateMiniTransportState();
    el("mp-fav").addEventListener("click", () => {
      const tr = musicQueue[musicIdx];
      if (!tr) return;
      if (tr.path) {
        call("toggle_music_favorite", { path: tr.path });
      } else if (tr.url) {
        call("toggle_online_favorite", {
          track: {
            id: tr.id || "",
            title: tr.title || "Трек",
            artist: tr.artist || "",
            album: tr.album || "",
            url: tr.url,
            thumbnail_url: tr.thumbnail_url || null,
            duration_seconds: Number(tr.duration_seconds || 0),
            duration_label: tr.duration_label || "",
            source: tr.source || "ytmusic",
          },
        });
      }
    });
    el("mp-vol").addEventListener("input", (e) => {
      const vol = Number(e.target.value);
      crossfadeTargetVol = vol;
      if (!crossfadeTimer) curAudio().volume = vol;
    });
    el("mp-vol").addEventListener("change", (e) => {
      const vol = Number(e.target.value);
      void call("save_eq_state", { preset: eqPreset, bands: eqBands, volume: vol });
    });
    el("mp-speed").addEventListener("change", (e) => {
      const r = Number(e.target.value);
      for (const d of decks) d.playbackRate = r;
      e.target.blur();
    });

    // Lyrics Modal + LRC Time-Sync Editor (2.4)
    el("mp-lyrics-btn").addEventListener("click", async () => {
      const tr = musicQueue[musicIdx];
      await ensureExpandedWindow();
      void openLyricsForTrack(tr, false);
    });
    el("lyrics-close-x").addEventListener("click", () => {
      ++lyricsReqSeq;
      setLyricsEditorMode(false);
      el("lyrics-backdrop").classList.add("hidden");
    });
    el("btn-lyrics-edit-toggle").addEventListener("click", () => setLyricsEditorMode(!lyricsEditMode));
    el("lyrics-editor-textarea").addEventListener("input", () => {
      lyricsDraftDirty = true;
      refreshLyricsEditorActivePreview();
    });
    el("btn-lrc-stamp-prev").addEventListener("click", () => {
      const lines = el("lyrics-editor-textarea").value.split(/\r?\n/);
      let nextIdx = Math.max(0, lrcSyncLineIdx - 1);
      while (nextIdx > 0 && !lines[nextIdx].trim()) {
        nextIdx--;
      }
      lrcSyncLineIdx = nextIdx;
      refreshLyricsEditorActivePreview();
    });
    el("btn-lrc-clear-ts").addEventListener("click", () => {
      const lines = el("lyrics-editor-textarea")
        .value.split(/\r?\n/)
        .map((ln) => ln.replace(/^(\[\d{1,3}:\d{2}(?:[.:]\d{1,3})?\]\s*)+/g, "").trim());
      lyricsDraftDirty = true;
      el("lyrics-editor-textarea").value = lines.join("\n");
      lrcSyncLineIdx = 0;
      refreshLyricsEditorActivePreview();
    });
    el("btn-lrc-stamp-next").addEventListener("click", () => {
      if (!isSameLyricsTrack(lyricsTrack, musicQueue[musicIdx])) {
        showToast("Сейчас играет другой трек — переключитесь на этот трек для разметки", "warning");
        return;
      }
      const ta = el("lyrics-editor-textarea");
      const lines = ta.value.split(/\r?\n/);
      while (lrcSyncLineIdx < lines.length && !lines[lrcSyncLineIdx].trim()) {
        lrcSyncLineIdx++;
      }
      if (lrcSyncLineIdx >= lines.length) {
        showToast("Все строки уже размечены!", "info");
        return;
      }
      const ts = formatLrcTimestamp(curAudio().currentTime || 0);
      const clean = lines[lrcSyncLineIdx].replace(/^(\[\d{1,3}:\d{2}(?:[.:]\d{1,3})?\]\s*)+/g, "").trim();
      lines[lrcSyncLineIdx] = `${ts} ${clean}`.trim();
      lyricsDraftDirty = true;
      ta.value = lines.join("\n");
      lrcSyncLineIdx++;
      while (lrcSyncLineIdx < lines.length && !lines[lrcSyncLineIdx].trim()) {
        lrcSyncLineIdx++;
      }
      refreshLyricsEditorActivePreview();
    });
    el("btn-lyrics-refresh").addEventListener("click", () => {
      if (lyricsTrack && !lyricsDetached) {
        if (lyricsDraftDirty && !window.confirm("Найти текст заново? Черновик останется в редакторе.")) return;
        void openLyricsForTrack(lyricsTrack, true);
      }
    });
    el("btn-lyrics-save").addEventListener("click", async () => {
      if (!lyricsTrack || lyricsDetached) return;
      const raw = (lyricsEditMode || lyricsDraftDirty)
        ? el("lyrics-editor-textarea").value
        : ((lyricsData && (lyricsData.raw_lrc || lyricsData.plain_text)) || "");
      if (!raw.trim()) return showToast("Текст пуст — нечего сохранять", "warning");
      if (!lyricsTrack.path) {
        try { await navigator.clipboard?.writeText(raw); } catch (_) {}
        showToast("Сохранение .lrc файла работает для скачанных треков (текст скопирован в буфер)", "info");
        return;
      }
      const target = lyricsTrack;
      const savingSeq = ++lyricsReqSeq;
      const saved = await call("save_track_lyrics", {
        filePath: target.path, rawLrc: raw, expectedIdentity: target.file_identity || null,
        expectedSize: target.size_bytes ?? null, expectedModified: target.modified_epoch ?? null,
      });
      if (!saved || savingSeq !== lyricsReqSeq || !isSameLyricsTrack(lyricsTrack, target) ||
          el("lyrics-backdrop").classList.contains("hidden")) return;
      if ((lyricsEditMode || lyricsDraftDirty) && el("lyrics-editor-textarea").value === raw) {
        lyricsDrafts.delete(draftKey(lyricsTrack));
        lyricsDraftDirty = false;
        await openLyricsForTrack(lyricsTrack, false);
      }
    });
    el("lyrics-body").addEventListener("click", (e) => {
      const line = e.target.closest("[data-lrc-ms]");
      if (!line) return;
      const ms = Number(line.dataset.lrcMs || 0);
      const curTr = musicQueue[musicIdx];
      const aud = curAudio();
      if (isSameLyricsTrack(curTr, lyricsTrack) && Number.isFinite(ms)) {
        stopCrossfadeTransition();
        crossfadeArmedForIdx = -1;
        aud.currentTime = ms / 1000;
        if (aud.paused) aud.play().catch(() => {});
      }
    });

    // EQ Modal
    el("mp-eq-btn").addEventListener("click", async () => {
      await ensureExpandedWindow();
      ensureAudioGraph();
      renderEqModal();
      el("eq-backdrop").classList.remove("hidden");
    });
    el("eq-close-x").addEventListener("click", () => el("eq-backdrop").classList.add("hidden"));
    el("btn-eq-done").addEventListener("click", () => el("eq-backdrop").classList.add("hidden"));
    el("btn-eq-reset").addEventListener("click", () => {
      eqPreset = "normal";
      eqBands = [0, 0, 0, 0, 0, 0, 0, 0, 0, 0];
      applyEqGains();
      renderEqModal();
      void call("save_eq_state", { preset: eqPreset, bands: eqBands, volume: Number(el("mp-vol").value || 0.9) });
    });
    el("eq-presets-row").addEventListener("click", async (e) => {
      const delCustom = e.target.closest("[data-eq-del-custom]");
      if (delCustom) {
        const delName = delCustom.dataset.eqDelCustom;
        await call("delete_custom_eq_preset", { name: delName });
        if (eqPreset.toLowerCase() === `user:${delName}`.toLowerCase()) {
          eqPreset = "normal";
          eqBands = [0, 0, 0, 0, 0, 0, 0, 0, 0, 0];
          applyEqGains();
        }
        renderEqModal();
        return;
      }
      const pickCustom = e.target.closest("[data-eq-custom]");
      if (pickCustom && state) {
        const cp = (state.config?.custom_eq_presets || []).find((p) => p.name === pickCustom.dataset.eqCustom);
        if (cp) {
          eqPreset = `user:${cp.name}`;
          eqBands = [...(cp.bands || [0, 0, 0, 0, 0, 0, 0, 0, 0, 0])];
          applyEqGains();
          renderEqModal();
          void call("save_eq_state", { preset: eqPreset, bands: eqBands, volume: Number(el("mp-vol").value || 0.9) });
        }
        return;
      }
      const btn = e.target.closest("[data-eq-preset]");
      if (!btn) return;
      eqPreset = btn.dataset.eqPreset;
      eqBands = [...EQ_PRESETS[eqPreset].bands];
      applyEqGains();
      renderEqModal();
      void call("save_eq_state", { preset: eqPreset, bands: eqBands, volume: Number(el("mp-vol").value || 0.9) });
    });
    el("btn-eq-save-preset")?.addEventListener("click", async () => {
      const name = (el("eq-custom-name")?.value || "").trim();
      if (!name) return showToast("Введите имя пресета", "warning");
      const savedSt = await call("save_custom_eq_preset", { name, bands: eqBands });
      if (savedSt) {
        eqPreset = `user:${name}`;
        el("eq-custom-name").value = "";
        renderEqModal();
      }
    });
    el("eq-sliders-grid").addEventListener("input", (e) => {
      const sl = e.target.closest("[data-eq-idx]");
      if (!sl) return;
      eqPreset = "custom";
      eqBands[Number(sl.dataset.eqIdx)] = Number(sl.value);
      applyEqGains();
      sl.previousElementSibling.textContent = Number(sl.value) > 0 ? `+${Number(sl.value).toFixed(1)}` : Number(sl.value).toFixed(1);
    });
    el("eq-sliders-grid").addEventListener("change", () => {
      void call("save_eq_state", { preset: eqPreset, bands: eqBands, volume: Number(el("mp-vol").value || 0.9) });
    });

    // Format Prompt Modal
    el("prompt-backdrop").addEventListener("click", (e) => {
      const qBtn = e.target.closest("[data-pq]");
      if (qBtn) {
        const [kind, q] = qBtn.dataset.pq.split(":");
        const set = kind === "v" ? selVideo : selMusic;
        promptAutoFallbackAppliedId = currentPromptId;
        if (set.has(q)) set.delete(q); else set.add(q);
        renderPrompt(state);
        return;
      }
      const aBtn = e.target.closest("[data-paudio]");
      if (aBtn) {
        selAudio = aBtn.dataset.paudio;
        renderPrompt(state);
        return;
      }
      const chk = e.target.closest("[data-pl-url]");
      if (chk) {
        if (chk.checked) selPlaylist.add(chk.dataset.plUrl);
        else selPlaylist.delete(chk.dataset.plUrl);
        const total = (state?.prompt?.playlist_entries || []).length;
        el("playlist-status").textContent = `Выбрано ${selPlaylist.size} из ${total}`;
      }
    });
    el("prompt-close-x").addEventListener("click", () => call("close_prompt"));
    el("btn-prompt-cancel").addEventListener("click", () => call("close_prompt"));
    el("btn-load-playlist").addEventListener("click", () => call("load_prompt_playlist"));
    el("btn-pl-all").addEventListener("click", () => {
      ((state && state.prompt && state.prompt.playlist_entries) || []).forEach((x) => selPlaylist.add(x.url));
      renderPrompt(state);
    });
    el("btn-pl-none").addEventListener("click", () => {
      selPlaylist.clear();
      renderPrompt(state);
    });
    el("btn-prompt-play").addEventListener("click", async () => {
      const p = state && state.prompt;
      if (p && p.urls && p.urls.length) {
        await call("close_prompt");
        await call("open_online_player", {
          url: p.urls[0],
          title: p.title,
          artist: p.subtitle || "",
          thumbnailUrl: p.metadata ? p.metadata.thumbnail_url : null,
          subtitleUrls: null,
          isLocalFile: false,
        });
      }
    });
    el("btn-prompt-confirm").addEventListener("click", () => {
      const qualities = [...selVideo, ...selMusic];
      const hasEntries = Boolean(state?.prompt?.playlist_loaded && (state.prompt.playlist_entries || []).length > 0);
      const pl = hasEntries ? [...selPlaylist] : null;
      call("confirm_download", {
        qualities,
        audio: selAudio,
        downloadSubtitles: el("prompt-subtitles").checked,
        sponsorblock: el("prompt-sponsorblock").checked,
        selectedPlaylistUrls: pl,
      });
    });

    // Settings Modal
    const closeSettingsModal = () => {
      if (state) applyTheme(state.config.theme);
      el("settings-backdrop").classList.add("hidden");
    };
    el("btn-settings").addEventListener("click", showSettingsModal);
    el("settings-close-x").addEventListener("click", closeSettingsModal);
    el("btn-settings-cancel").addEventListener("click", closeSettingsModal);
    el("cfg-theme").addEventListener("change", (e) => applyTheme(e.target.value));
    document.querySelectorAll(".tab-btn").forEach((b, idx) =>
      b.addEventListener("click", () => {
        document.querySelectorAll(".tab-btn").forEach((x) => x.classList.toggle("active", x === b));
        document.querySelectorAll(".tab-panel").forEach((p) => p.classList.toggle("active", p.dataset.panel === b.dataset.tab));
        el("tab-indicator").style.transform = `translateX(${idx * 100}%)`;
      })
    );
    el("btn-browse-video").addEventListener("click", async () => {
      const p = await call("pick_folder", { initialDir: el("cfg-video-dir").value || null });
      if (p) el("cfg-video-dir").value = p;
    });
    el("btn-browse-music").addEventListener("click", async () => {
      const p = await call("pick_folder", { initialDir: el("cfg-music-dir").value || null });
      if (p) el("cfg-music-dir").value = p;
    });
    el("btn-browse-cookies").addEventListener("click", async () => {
      const p = await call("pick_cookies_file");
      if (p) el("cfg-cookies-file").value = p;
    });
    el("btn-clear-cookies").addEventListener("click", () => { el("cfg-cookies-file").value = ""; });
    el("btn-open-tags-settings").addEventListener("click", () => el("tags-backdrop").classList.remove("hidden"));
    el("btn-check-subs-settings").addEventListener("click", () => call("check_subscriptions_now"));
    el("btn-update-ytdlp").addEventListener("click", async () => {
      const btn = el("btn-update-ytdlp");
      if (btn?.disabled) return;
      if (btn) btn.disabled = true;
      try {
        await invoke("update_ytdlp_now");
      } catch (e) {
        showToast(String(e), "error");
        if (btn && !state?.updates?.updating_ytdlp) btn.disabled = false;
      }
    });
    el("btn-check-updates").addEventListener("click", () => call("check_github_updates"));
    el("ota-status-box").addEventListener("click", (e) => {
      if (e.target.closest("#btn-download-update")) {
        void call("download_github_update");
      } else if (e.target.closest("#btn-apply-update-settings")) {
        void call("apply_downloaded_update");
      }
    });
    el("btn-banner-apply-update").addEventListener("click", () => call("apply_downloaded_update"));
    el("btn-update-restart").addEventListener("click", () => call("apply_downloaded_update"));
    el("btn-update-later").addEventListener("click", () => call("dismiss_update_prompt"));
    el("update-prompt-close-x").addEventListener("click", () => call("dismiss_update_prompt"));
    // Pre-Download Music Source Picker Modal
    el("probe-close-x").addEventListener("click", () => call("close_music_probe"));
    el("btn-probe-cancel").addEventListener("click", () => call("close_music_probe"));
    el("btn-probe-recheck").addEventListener("click", () => {
      const anc = state && state.music_probe && state.music_probe.anchor;
      if (anc) call("probe_music_sources", { track: anc });
    });
    el("btn-probe-toggle-fmt").addEventListener("click", () => {
      el("probe-fmt-select").classList.toggle("hidden");
    });
    el("probe-fmt-select").addEventListener("change", () => {
      const fmtMap = { audio_mp3: "MP3", audio_flac: "FLAC", audio_m4a: "M4A", audio_opus: "OPUS", audio_source: "Исходный" };
      el("probe-fmt-summary").textContent = fmtMap[el("probe-fmt-select").value] || "MP3";
      state && renderMusicProbeModal(state);
    });
    el("probe-candidates-list").addEventListener("click", (e) => {
      const prevBtn = e.target.closest("[data-preview-cand]");
      if (prevBtn && state && state.music_probe) {
        const cands = state.music_probe.candidates || [];
        const list = cands.map((c) => ({ ...c.entry, is_local: false }));
        playMusicTrackAt(Number(prevBtn.dataset.previewCand), list);
        return;
      }
      const card = e.target.closest("[data-pick-cand]");
      if (card && state) {
        selectedProbeIdx = Number(card.dataset.pickCand);
        renderMusicProbeModal(state);
      }
    });
    el("btn-probe-confirm").addEventListener("click", () => {
      const mp = state && state.music_probe;
      const list = (mp && mp.candidates) || [];
      const cand = list[selectedProbeIdx] || list[0];
      if (!cand) return showToast("Нет доступных источников", "warning");
      call("confirm_probed_music_download", {
        entry: cand.entry,
        format: el("probe-fmt-select").value,
        useSpotifyMeta: el("probe-use-sp-meta").checked,
        spotifyMeta: mp.spotify_metadata || null,
      });
    });

    el("btn-test-proxy")?.addEventListener("click", async () => {
      const statusEl = el("proxy-test-status");
      if (statusEl) statusEl.textContent = "Проверяем подключение...";
      try {
        const res = await invoke("test_network_proxy", { proxy: el("cfg-proxy").value });
        if (statusEl) {
          statusEl.style.color = "var(--success)";
          statusEl.textContent = res;
        }
      } catch (e) {
        if (statusEl) {
          statusEl.style.color = "var(--error)";
          statusEl.textContent = String(e);
        }
      }
    });

    el("btn-settings-save").addEventListener("click", async () => {
      const saved = await call("save_settings", {
        payload: {
          theme: el("cfg-theme").value,
          default_video_format: el("cfg-default-video-fmt").value,
          video_audio: el("cfg-video-audio").value,
          video_dir: el("cfg-video-dir").value,
          download_subtitles: el("cfg-download-subtitles").checked,
          sponsorblock_enabled: el("cfg-sponsorblock").checked,
          sponsorblock_categories: el("cfg-sb-categories")?.value || "sponsor",
          embed_chapters: Boolean(el("cfg-embed-chapters")?.checked),
          split_chapters: Boolean(el("cfg-split-chapters")?.checked),
          video_quality_stream: el("cfg-video-stream-qual")?.value || "1080",
          music_dir: el("cfg-music-dir").value,
          default_music_format: el("cfg-default-music-fmt").value,
          max_concurrent: Number(el("cfg-max-concurrent").value),
          proxy: el("cfg-proxy").value,
          cookies_browser: el("cfg-cookies-browser").value,
          cookies_file: el("cfg-cookies-file").value,
          po_token: el("cfg-po-token")?.value || "",
          auto_check_subscriptions: el("cfg-auto-check-subs").checked,
          auto_check_interval_hours: Number(el("cfg-sub-interval").value),
          auto_download_subscriptions: el("cfg-auto-dl-subs").checked,
          auto_update: el("cfg-auto-update").checked,
          auto_engine: el("auto-engine").checked,
          skip_duplicates: el("cfg-skip-duplicates").checked,
          auto_fetch_lyrics: el("cfg-auto-fetch-lyrics").checked,
          crossfade_seconds: Number(el("cfg-crossfade-sec").value || 0),
          auto_mix_wave: el("cfg-auto-mix-wave").checked,
          normalize_volume: Boolean(el("cfg-normalize-volume")?.checked),
          smart_folders: el("cfg-smart-folders").checked,
          minimize_to_tray: el("cfg-minimize-tray").checked,
          media_keys_enabled: el("cfg-media-keys").checked,
          clipboard_watch: el("cfg-clipboard-watch").checked,
        },
      });
      if (saved) el("settings-backdrop").classList.add("hidden");
    });

    // Video Player Sync + Subtitles + PiP + Volume + Shortcuts + Position Resume
    const pv = el("player-video");
    const pa = el("player-audio");
    const syncPlayerVolume = () => {
      const vol = Number(el("player-vol")?.value ?? 1);
      const muted = Boolean(pv.muted && (!waitingDashAudio || pa.muted));
      if (waitingDashAudio) pa.volume = vol;
      else pv.volume = vol;
      const mb = el("btn-player-mute");
      if (mb) mb.textContent = muted || vol === 0 ? "🔇" : "🔊";
    };
    el("player-close-x").addEventListener("click", () => call("close_online_player"));
    el("btn-player-download")?.addEventListener("click", async () => {
      const srcUrl = (state && state.player && state.player.url) || currentVideoKey;
      await call("close_online_player");
      if (srcUrl && /^https?:\/\//i.test(srcUrl)) {
        await call("open_download_prompt", { rawText: srcUrl });
      }
    });
    el("btn-player-play").addEventListener("click", () => {
      if (pv.paused && !dashPausedForAudio) {
        dashPausedForAudio = false;
        pv.play().catch(() => {});
        if (waitingDashAudio) pa.play().catch(() => {});
        showVideoHud("▶");
      } else {
        dashPausedForAudio = false;
        pv.pause();
        if (waitingDashAudio) pa.pause();
        showVideoHud("⏸");
      }
    });
    el("player-vol")?.addEventListener("input", (e) => {
      const vol = Number(e.target.value);
      if (vol > 0) lastNonZeroPlayerVol = vol;
      if (waitingDashAudio) { pa.muted = vol === 0; pa.volume = vol; }
      else { pv.muted = vol === 0; pv.volume = vol; }
      syncPlayerVolume();
    });
    el("btn-player-mute")?.addEventListener("click", () => {
      const slider = el("player-vol");
      const curVol = Number(slider?.value ?? 1);
      const isMutedNow = (waitingDashAudio ? pa.muted : pv.muted) || curVol === 0;
      if (isMutedNow) {
        const restoreVol = lastNonZeroPlayerVol > 0 ? lastNonZeroPlayerVol : 0.8;
        if (slider && curVol === 0) slider.value = String(restoreVol);
        if (waitingDashAudio) { pa.muted = false; if (curVol === 0) pa.volume = restoreVol; }
        else { pv.muted = false; if (curVol === 0) pv.volume = restoreVol; }
      } else {
        if (curVol > 0) lastNonZeroPlayerVol = curVol;
        if (waitingDashAudio) pa.muted = true;
        else pv.muted = true;
      }
      syncPlayerVolume();
      showVideoHud((waitingDashAudio ? pa.muted : pv.muted) ? "🔇 Без звука" : "🔊 Звук вкл");
    });
    el("player-sub-select")?.addEventListener("change", (e) => {
      currentVideoSubIdx = Number(e.target.value);
      void loadVideoSubtitleTrack(currentVideoUrls, currentVideoSubIdx);
      e.target.blur();
    });
    el("btn-player-pip")?.addEventListener("click", async () => {
      try {
        if (document.pictureInPictureElement) await document.exitPictureInPicture();
        else if (pv.requestPictureInPicture) await pv.requestPictureInPicture();
      } catch (e) {
        showToast(`PiP недоступен: ${e}`, "info");
      }
    });
    el("player-speed").addEventListener("change", (e) => {
      const r = Number(e.target.value);
      pv.defaultPlaybackRate = r;
      pv.playbackRate = r;
      if (waitingDashAudio) {
        pa.defaultPlaybackRate = r;
        pa.playbackRate = r;
      }
      showVideoHud(`${r}x`);
      e.target.blur();
    });
    el("btn-player-fs").addEventListener("click", () => {
      const fsTarget = el("player-stage")?.closest(".player-modal") || el("player-stage");
      if (!document.fullscreenElement) fsTarget.requestFullscreen?.().catch(() => {});
      else document.exitFullscreen?.().catch(() => {});
    });
    pv.addEventListener("pause", () => {
      if (waitingDashAudio && !dashPausedForAudio && !pa.paused) pa.pause();
    });
    pv.addEventListener("waiting", () => {
      if (waitingDashAudio && !pa.paused) pa.pause();
    });
    pv.addEventListener("playing", () => {
      if (waitingDashAudio) {
        dashPausedForAudio = false;
        if (pa.readyState >= 1) pa.currentTime = pv.currentTime;
        pa.play().catch(() => {});
      }
    });
    pa.addEventListener("waiting", () => {
      if (waitingDashAudio && !pv.paused) {
        dashPausedForAudio = true;
        pv.pause();
      }
    });
    const resumeDashFromAudio = () => {
      if (!waitingDashAudio) return;
      if (dashPausedForAudio && pa.readyState >= 2) {
        dashPausedForAudio = false;
        if (pa.readyState >= 1) pa.currentTime = pv.currentTime;
        pv.play().catch(() => {});
        if (pa.paused) pa.play().catch(() => {});
      } else if (!pv.paused && pa.paused && pv.readyState >= 3) {
        if (pa.readyState >= 1) pa.currentTime = pv.currentTime;
        pa.play().catch(() => {});
      }
    };
    pa.addEventListener("canplay", resumeDashFromAudio);
    pa.addEventListener("playing", resumeDashFromAudio);
    pv.addEventListener("seeked", () => {
      if (waitingDashAudio && pa.readyState >= 1) pa.currentTime = pv.currentTime;
    });
    pv.addEventListener("ended", () => {
      dashPausedForAudio = false;
      if (waitingDashAudio) pa.pause();
    });
    const showPlayerMediaError = (msg) => {
      playerLocalMediaError = msg;
      const errEl = el("player-error");
      if (errEl) {
        errEl.textContent = msg;
        errEl.classList.remove("hidden");
      }
      el("player-loading")?.classList.add("hidden");
      waitingDashAudio = false;
      dashPausedForAudio = false;
      pv.pause();
      pa.pause();
    };
    pv.addEventListener("error", () => {
      if (!pv.getAttribute("src")) return;
      showPlayerMediaError("Не удалось воспроизвести видеопоток. Попробуйте открыть заново или скачать файл.");
    });
    pa.addEventListener("error", () => {
      if (!waitingDashAudio || !pa.getAttribute("src")) return;
      showPlayerMediaError("Ошибка загрузки аудиодорожки потока. Попробуйте заново или скачайте видео.");
    });
    pv.addEventListener("timeupdate", () => {
      if (!videoSeekDragging && pv.duration) {
        el("player-time-cur").textContent = fmtTime(pv.currentTime);
        el("player-time-dur").textContent = fmtTime(pv.duration);
        el("player-seek").value = String(Math.round((pv.currentTime / pv.duration) * 1000));
      }
      if (waitingDashAudio && pa.readyState >= 3 && Math.abs(pv.currentTime - pa.currentTime) > 0.25) {
        pa.currentTime = pv.currentTime;
      }
      const subOv = el("player-subtitles-overlay");
      if (videoSubsCues.length) {
        const activeTexts = videoSubsCues
          .filter((c) => pv.currentTime >= c.start && pv.currentTime <= c.end)
          .map((c) => c.text);
        subOv.classList.toggle("hidden", activeTexts.length === 0);
        if (activeTexts.length) subOv.textContent = activeTexts.join("\n");
      } else {
        subOv.classList.add("hidden");
      }
      if (currentVideoKey && pv.duration >= 60 && !pv.paused && Date.now() - lastVideoPosSavedAt > 5000) {
        lastVideoPosSavedAt = Date.now();
        const curS = Math.floor(pv.currentTime || 0);
        const saveS = curS > 5 && curS < pv.duration - 10 ? curS : 0;
        if (state?.config) {
          state.config.video_positions = state.config.video_positions || {};
          if (saveS > 0) state.config.video_positions[currentVideoKey] = saveS;
          else delete state.config.video_positions[currentVideoKey];
        }
        invoke("save_video_position", { key: currentVideoKey, seconds: saveS }).catch(() => {});
      }
    });
    const releaseVideoSeekDrag = () => { videoSeekDragging = false; };
    el("player-seek").addEventListener("input", () => {
      videoSeekDragging = true;
      if (pv.duration) {
        el("player-time-cur").textContent = fmtTime((el("player-seek").value / 1000) * pv.duration);
      }
    });
    el("player-seek").addEventListener("pointerup", releaseVideoSeekDrag);
    el("player-seek").addEventListener("pointercancel", releaseVideoSeekDrag);
    el("player-seek").addEventListener("blur", releaseVideoSeekDrag);
    el("player-seek").addEventListener("change", () => {
      videoSeekDragging = false;
      if (pv.duration) {
        const t = (el("player-seek").value / 1000) * pv.duration;
        pv.currentTime = t;
        if (waitingDashAudio && pa.readyState >= 1) pa.currentTime = t;
      }
    });

    // Global keyboard shortcuts
    document.addEventListener("keydown", (e) => {
      if (e.key === "Escape") {
        if (!el("lan-sync-backdrop").classList.contains("hidden")) return void el("lan-sync-backdrop").classList.add("hidden");
        if (!el("upnext-backdrop").classList.contains("hidden")) return void el("upnext-backdrop").classList.add("hidden");
        if (!el("lyrics-backdrop").classList.contains("hidden")) {
          setLyricsEditorMode(false);
          return void el("lyrics-backdrop").classList.add("hidden");
        }
        if (!el("update-prompt-backdrop").classList.contains("hidden")) return void call("dismiss_update_prompt");
        if (!el("player-backdrop").classList.contains("hidden")) return void call("close_online_player");
        if (!el("eq-backdrop").classList.contains("hidden")) return void el("eq-backdrop").classList.add("hidden");
        if (!el("edit-track-backdrop").classList.contains("hidden")) return void el("edit-track-backdrop").classList.add("hidden");
        if (!el("pl-pick-backdrop").classList.contains("hidden")) return void el("pl-pick-backdrop").classList.add("hidden");
        if (!el("tags-backdrop").classList.contains("hidden")) return void el("tags-backdrop").classList.add("hidden");
        if (!el("settings-backdrop").classList.contains("hidden")) return void closeSettingsModal();
        if (!el("music-probe-backdrop").classList.contains("hidden")) return void call("close_music_probe");
        if (!el("prompt-backdrop").classList.contains("hidden")) return void call("close_prompt");
        return;
      }
      const activeEl = document.activeElement;
      const tag = activeEl && activeEl.tagName;
      const inputType = tag === "INPUT" ? String(activeEl.type || "").toLowerCase() : "";
      const isTextControl =
        (tag === "INPUT" && !["range", "checkbox", "radio", "button"].includes(inputType)) ||
        tag === "TEXTAREA" ||
        Boolean(activeEl && activeEl.isContentEditable);
      const videoOpen = !el("player-backdrop").classList.contains("hidden");
      if (videoOpen) {
        if (isTextControl || tag === "SELECT" || e.ctrlKey || e.metaKey || e.altKey) return;
        const pv = el("player-video");
        const pa = el("player-audio");
        if (e.code === "Space" || e.code === "KeyK") {
          e.preventDefault();
          el("btn-player-play").click();
          return;
        }
        if (e.code === "KeyF") {
          e.preventDefault();
          el("btn-player-fs").click();
          return;
        }
        if (e.code === "KeyM") {
          e.preventDefault();
          el("btn-player-mute")?.click();
          return;
        }
        if (e.key === "ArrowLeft" || e.code === "KeyJ") {
          e.preventDefault();
          const delta = e.code === "KeyJ" ? 10 : 5;
          pv.currentTime = Math.max(0, (pv.currentTime || 0) - delta);
          if (waitingDashAudio && pa.readyState >= 1) pa.currentTime = pv.currentTime;
          showVideoHud(`⏪ -${delta}с`);
          return;
        }
        if (e.key === "ArrowRight" || e.code === "KeyL") {
          e.preventDefault();
          const delta = e.code === "KeyL" ? 10 : 5;
          pv.currentTime = Math.min(pv.duration || 1e9, (pv.currentTime || 0) + delta);
          if (waitingDashAudio && pa.readyState >= 1) pa.currentTime = pv.currentTime;
          showVideoHud(`⏩ +${delta}с`);
          return;
        }
        if (e.key === "ArrowUp" || e.key === "ArrowDown") {
          e.preventDefault();
          const vs = el("player-vol");
          if (vs) {
            const nextV = Math.max(0, Math.min(1, Number(vs.value || 1) + (e.key === "ArrowUp" ? 0.05 : -0.05)));
            vs.value = String(nextV);
            vs.dispatchEvent(new Event("input"));
            showVideoHud(`🔊 ${Math.round(nextV * 100)}%`);
          }
          return;
        }
        if (e.code === "KeyC" && currentVideoUrls.length) {
          const nextIdx = currentVideoSubIdx >= 0 ? -1 : 0;
          currentVideoSubIdx = nextIdx;
          const subSel = el("player-sub-select");
          if (subSel) subSel.value = String(nextIdx);
          void loadVideoSubtitleTrack(currentVideoUrls, nextIdx);
          showVideoHud(nextIdx >= 0 ? "📝 Субтитры: ВКЛ" : "📝 Субтитры: ВЫКЛ");
          return;
        }
        return;
      }
      if (tag === "INPUT" || tag === "TEXTAREA" || tag === "SELECT" || isTextControl) return;
      if (e.ctrlKey || e.metaKey || e.altKey) return;
      if (compactMiniMode || document.querySelector(".modal-backdrop:not(.hidden), dialog[open]")) return;
      if (e.code === "KeyS") showSettingsModal();
      else if (e.code === "KeyV" && state?.config?.active_section !== "music" && activeVideoTab === "download") el("btn-paste").click();
      else if (e.code === "KeyC") {
        const curSec = state?.config?.active_section || "video";
        const hasActive = (state?.queue || []).some(
          (q) => (q.status === "pending" || q.status === "downloading") && (curSec === "music" ? q.section === "music" : q.section !== "music")
        );
        if (hasActive) call("cancel_all_downloads", { section: curSec });
      }
    });
  }

  function renderPlaylistPicker() {
    if (!state) return;
    const pls = state.config.music_playlists || [];
    el("pl-pick-list").innerHTML = pls.length
      ? pls
          .map((pl) => {
            const has = currentPlPickOnlineTrack
              ? (pl.online_tracks || []).some((x) => x.url === currentPlPickOnlineTrack.url)
              : (pl.track_paths || []).includes(currentPlPickTrackPath);
            const cnt = (pl.track_paths || []).length + (pl.online_tracks || []).length;
            return `<label class="pl-row"><input type="checkbox" data-pl-assign="${esc(pl.id)}" ${has ? "checked" : ""}/><span>${esc(pl.name)}</span><span class="spacer"></span><span class="muted-note">${cnt}</span></label>`;
          })
          .join("")
      : `<div class="muted-note">Создайте первый плейлист ниже.</div>`;
    el("pl-pick-list").querySelectorAll("[data-pl-assign]").forEach((cb) =>
      cb.addEventListener("change", () => {
        if (currentPlPickOnlineTrack) {
          call("toggle_online_track_in_playlist", { playlistId: cb.dataset.plAssign, track: currentPlPickOnlineTrack });
        } else {
          if (!currentPlPickTrackPath) return showToast("Трек недоступен", "warning");
          call("toggle_track_in_playlist", { playlistId: cb.dataset.plAssign, trackPath: currentPlPickTrackPath, expectedIdentity: currentPickIdentity });
        }
      })
    );
  }

  document.addEventListener("DOMContentLoaded", async () => {
    initEvents();
    await listen("state-changed", scheduleRefresh);
    await listen("download-progress", (ev) => {
      const d = ev.payload || {};
      if (d.item_id != null) {
        document.querySelectorAll(`[data-qitem-id="${d.item_id}"]`).forEach((card) => {
          const stEl = card.querySelector(".q-status");
          const barEl = card.querySelector(".q-mini-bar-fill");
          if (stEl && d.stage_label) stEl.textContent = d.stage_label;
          if (barEl && typeof d.percent === "number") {
            barEl.style.width = `${Math.max(0, Math.min(100, Math.round(d.percent)))}%`;
          }
        });
      }
      if (typeof d.overall_percent === "number") {
        el("progress-pct").textContent = `${Math.round(d.overall_percent)}%`;
        el("progress-fill").style.width = `${Math.max(0, Math.min(100, d.overall_percent))}%`;
      }
      if (d.overall_label) {
        el("progress-status").textContent = `● ${d.overall_label}`;
      }
    });
    await listen("app-toast", (ev) => {
      const t = ev.payload || {};
      if (t.id && t.id > lastToastId) {
        lastToastId = t.id;
        showToast(t.message, t.severity || "info");
      }
    });
    await listen("media-control", (ev) => {
      const p = ev.payload || {};
      const aud = curAudio();
      const pv = el("player-video");
      const pa = el("player-audio");
      const videoOpen = !el("player-backdrop").classList.contains("hidden");
      if (p.action === "toggle") {
        if (videoOpen) el("btn-player-play").click();
        else el("mp-play").click();
      } else if (p.action === "play") {
        if (videoOpen && pv.paused) el("btn-player-play").click();
        else if (!videoOpen && aud.paused) el("mp-play").click();
      } else if (p.action === "pause") {
        if (videoOpen && (!pv.paused || dashPausedForAudio)) el("btn-player-play").click();
        else if (!videoOpen) {
          playReqSeq += 1;
          stopCrossfadeTransition();
          if (!aud.paused) aud.pause();
          else syncSmtcNow(false);
        }
      } else if (p.action === "next") {
        if (!videoOpen) void playNextMusic(false);
      } else if (p.action === "prev") {
        if (!videoOpen) playPrevMusic();
      } else if (p.action === "stop") {
        if (videoOpen) {
          dashPausedForAudio = false;
          pv.pause();
          if (waitingDashAudio) pa.pause();
        } else {
          playReqSeq += 1;
          stopCrossfadeTransition();
          aud.pause();
          aud.currentTime = 0;
          syncSmtcNow(false);
        }
      } else if (p.action === "seek_fwd") {
        if (videoOpen && Number.isFinite(pv.duration)) {
          pv.currentTime = Math.min(pv.duration, pv.currentTime + (p.position_ms || 10000) / 1000);
          if (waitingDashAudio && pa.readyState >= 1) pa.currentTime = pv.currentTime;
        } else if (!videoOpen && Number.isFinite(aud.duration)) {
          stopCrossfadeTransition();
          crossfadeArmedForIdx = -1;
          aud.currentTime = Math.min(aud.duration, aud.currentTime + (p.position_ms || 10000) / 1000);
        }
      } else if (p.action === "seek_back") {
        if (videoOpen && Number.isFinite(pv.duration)) {
          pv.currentTime = Math.max(0, pv.currentTime - (p.position_ms || 10000) / 1000);
          if (waitingDashAudio && pa.readyState >= 1) pa.currentTime = pv.currentTime;
        } else if (!videoOpen && Number.isFinite(aud.duration)) {
          stopCrossfadeTransition();
          crossfadeArmedForIdx = -1;
          aud.currentTime = Math.max(0, aud.currentTime - (p.position_ms || 10000) / 1000);
        }
      } else if (p.action === "seek_abs" && typeof p.position_ms === "number") {
        if (videoOpen && Number.isFinite(pv.duration)) {
          pv.currentTime = Math.max(0, Math.min(pv.duration, p.position_ms / 1000));
          if (waitingDashAudio && pa.readyState >= 1) pa.currentTime = pv.currentTime;
        } else if (!videoOpen && Number.isFinite(aud.duration)) {
          stopCrossfadeTransition();
          crossfadeArmedForIdx = -1;
          aud.currentTime = Math.max(0, Math.min(aud.duration, p.position_ms / 1000));
        }
      }
    });
    const checkClipboardPrompt = async () => {
      if (compactMiniMode) return;
      if (state && state.config && state.config.clipboard_watch === false) return;
      try {
        const raw = await invoke("paste_clipboard");
        const m = String(raw || "").match(/(https?:\/\/(?:[a-z0-9-]+\.)*(?:youtube\.com|youtu\.be|music\.youtube\.com|soundcloud\.com|spotify\.com|spotify\.link)[^\s"'<>]*)/i);
        if (!m) return;
        const foundUrl = m[1];
        if (
          foundUrl === clipboardDismissedUrl ||
          foundUrl === (el("url-input")?.value || "").trim() ||
          foundUrl === (el("music-search-input")?.value || "").trim()
        ) return;
        pendingClipboardUrl = foundUrl;
        const label = foundUrl.length > 68 ? foundUrl.slice(0, 68) + "…" : foundUrl;
        el("clipboard-banner-text").textContent = `📋 Найдена ссылка в буфере: ${label}`;
        el("clipboard-banner").classList.remove("hidden");
      } catch (_) {}
    };
    window.addEventListener("focus", () => { void checkClipboardPrompt(); });
    await bootstrapInitialStateAndConfirm();
    void checkClipboardPrompt();
  });
})();
