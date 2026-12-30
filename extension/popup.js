const BRIDGE_URL = "http://127.0.0.1:47651";

const THEMES = [
  { id: "auto", label: "Auto" },
  { id: "dark", label: "Volt Dark" },
  { id: "light", label: "Light" },
  { id: "midnight", label: "Midnight" }
];

const statusBadge = document.getElementById("statusBadge");
const statusText = document.getElementById("statusText");
const themeBtn = document.getElementById("themeBtn");
const themeLabel = document.getElementById("themeLabel");
const cleanToggleBtn = document.getElementById("cleanToggleBtn");
const sendTabBtn = document.getElementById("sendTabBtn");
const videoCard = document.getElementById("videoCard");
const sendYtBtn = document.getElementById("sendYtBtn");
const back10Btn = document.getElementById("back10Btn");
const fwd10Btn = document.getElementById("fwd10Btn");
const pipBtn = document.getElementById("pipBtn");
const sendAllBtn = document.getElementById("sendAllBtn");
const copyAllBtn = document.getElementById("copyAllBtn");
const sendSelBtn = document.getElementById("sendSelBtn");
const mdBtn = document.getElementById("mdBtn");
const qrBtn = document.getElementById("qrBtn");
const qrBox = document.getElementById("qrBox");
const qrImg = document.getElementById("qrImg");
const reloadTabBtn = document.getElementById("reloadTabBtn");
const muteTabBtn = document.getElementById("muteTabBtn");
const playPauseBtn = document.getElementById("playPauseBtn");
const clipInput = document.getElementById("clipInput");
const sendClipBtn = document.getElementById("sendClipBtn");
const toast = document.getElementById("toast");

let activeTab = null;
let cleanUrlsEnabled = true;

function formatTime(sec) {
  const s = Math.max(0, Math.floor(sec || 0));
  const h = Math.floor(s / 3600);
  const m = Math.floor((s % 3600) / 60);
  const r = s % 60;
  const pad = (n) => String(n).padStart(2, "0");
  return h > 0 ? `${h}:${pad(m)}:${pad(r)}` : `${pad(m)}:${pad(r)}`;
}

function cleanUrl(raw) {
  if (!cleanUrlsEnabled || !raw) return raw;
  try {
    const u = new URL(raw);
    ["utm_source", "utm_medium", "utm_campaign", "utm_term", "utm_content", "fbclid", "gclid", "si", "igshid", "ref_src"].forEach((p) => u.searchParams.delete(p));
    return u.toString();
  } catch {
    return raw;
  }
}

function resolveAutoTheme() {
  return window.matchMedia("(prefers-color-scheme: light)").matches ? "light" : "dark";
}

function applyTheme(themeId) {
  const valid = THEMES.find((t) => t.id === themeId) || THEMES[0];
  const effective = valid.id === "auto" ? resolveAutoTheme() : valid.id;
  if (effective === "dark") document.documentElement.removeAttribute("data-theme");
  else document.documentElement.setAttribute("data-theme", effective);
  themeLabel.textContent = valid.label;
  try { localStorage.setItem("movodesk_ext_theme", valid.id); } catch {}
}

themeBtn.addEventListener("click", () => {
  let cur = "auto";
  try { cur = localStorage.getItem("movodesk_ext_theme") || "auto"; } catch {}
  const idx = THEMES.findIndex((t) => t.id === cur);
  const next = THEMES[(idx + 1) % THEMES.length];
  applyTheme(next.id);
  showToast(`Theme: ${next.label}`);
});

cleanToggleBtn.addEventListener("click", () => {
  cleanUrlsEnabled = !cleanUrlsEnabled;
  cleanToggleBtn.classList.toggle("active", cleanUrlsEnabled);
  try { localStorage.setItem("movodesk_clean_urls", cleanUrlsEnabled ? "1" : "0"); } catch {}
  showToast(cleanUrlsEnabled ? "Clean URLs ON (no tracking params)" : "Clean URLs OFF");
});

function showToast(msg, isError = false) {
  toast.textContent = msg;
  toast.classList.toggle("error", isError);
  toast.classList.remove("hidden");
  window.setTimeout(() => toast.classList.add("hidden"), 2500);
}

async function sendText(text, successMsg) {
  if (!text || !text.trim()) return showToast("Nothing to send", true);
  try {
    const res = await fetch(`${BRIDGE_URL}/api/ext/send-clip`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ text: text.trim() })
    });
    const data = await res.json().catch(() => ({}));
    if (res.ok && data.ok !== false) showToast(successMsg);
    else showToast(data.error || "Could not reach phone", true);
  } catch {
    showToast("Open MovoDesk on Windows first", true);
  }
}

async function checkStatus() {
  try {
    const res = await fetch(`${BRIDGE_URL}/api/ext/status`);
    if (!res.ok) throw new Error("bad status");
    const data = await res.json();
    if (data.connected) {
      statusBadge.classList.add("online");
      statusText.textContent = data.device || "Connected";
    } else {
      statusBadge.classList.remove("online");
      statusText.textContent = "PC Ready";
    }
  } catch {
    statusBadge.classList.remove("online");
    statusText.textContent = "App Offline";
  }
}

async function detectVideoInfo() {
  if (!activeTab?.id) return;
  try {
    const [{ result }] = await chrome.scripting.executeScript({
      target: { tabId: activeTab.id },
      func: () => {
        const v = document.querySelector("video");
        return v ? { hasVideo: true, time: Math.floor(v.currentTime || 0), rate: v.playbackRate || 1 } : { hasVideo: false };
      }
    });
    if (result?.hasVideo) {
      videoCard.classList.remove("hidden");
      sendYtBtn.textContent = `Video @ ${formatTime(result.time)}`;
      document.querySelectorAll(".speed-btn").forEach((b) => {
        b.classList.toggle("active", Math.abs(Number(b.dataset.speed) - result.rate) < 0.05);
      });
    }
  } catch {}
}

async function skipVideo(deltaSeconds) {
  if (!activeTab?.id) return;
  try {
    const [{ result: sec }] = await chrome.scripting.executeScript({
      target: { tabId: activeTab.id },
      args: [deltaSeconds],
      func: (delta) => {
        const m = document.querySelector("video, audio");
        if (!m) return null;
        m.currentTime = Math.max(0, m.currentTime + delta);
        return Math.floor(m.currentTime);
      }
    });
    if (sec !== null) {
      sendYtBtn.textContent = `Video @ ${formatTime(sec)}`;
      showToast(deltaSeconds < 0 ? `Rewound ${Math.abs(deltaSeconds)}s` : `Skipped +${deltaSeconds}s`);
    } else showToast("No video found", true);
  } catch {
    showToast("Cannot control media here", true);
  }
}

document.querySelectorAll(".speed-btn").forEach((btn) => {
  btn.addEventListener("click", async () => {
    const rate = Number(btn.dataset.speed);
    if (!activeTab?.id) return;
    try {
      await chrome.scripting.executeScript({
        target: { tabId: activeTab.id },
        args: [rate],
        func: (r) => { document.querySelectorAll("video, audio").forEach((m) => (m.playbackRate = r)); }
      });
      document.querySelectorAll(".speed-btn").forEach((b) => b.classList.remove("active"));
      btn.classList.add("active");
      showToast(`Speed: ${rate}×`);
    } catch {
      showToast("Cannot change speed here", true);
    }
  });
});

pipBtn.addEventListener("click", async () => {
  if (!activeTab?.id) return;
  try {
    const [{ result: mode }] = await chrome.scripting.executeScript({
      target: { tabId: activeTab.id },
      func: async () => {
        const v = document.querySelector("video");
        if (!v) return "none";
        if (document.pictureInPictureElement) {
          await document.exitPictureInPicture();
          return "exit";
        }
        await v.requestPictureInPicture();
        return "enter";
      }
    });
    if (mode === "enter") showToast("Picture-in-Picture ON");
    else if (mode === "exit") showToast("Picture-in-Picture OFF");
    else showToast("No video found", true);
  } catch {
    showToast("PiP blocked on this page", true);
  }
});

async function init() {
  try {
    applyTheme(localStorage.getItem("movodesk_ext_theme") || "auto");
    cleanUrlsEnabled = localStorage.getItem("movodesk_clean_urls") !== "0";
    cleanToggleBtn.classList.toggle("active", cleanUrlsEnabled);
  } catch {
    applyTheme("auto");
  }
  await checkStatus();
  const [tab] = await chrome.tabs.query({ active: true, currentWindow: true });
  activeTab = tab || null;
  if (activeTab?.mutedInfo?.muted) muteTabBtn.textContent = "Unmute Tab";
  await detectVideoInfo();
}

sendTabBtn.addEventListener("click", async () => {
  if (!activeTab?.url) return showToast("No active tab URL", true);
  await sendText(cleanUrl(activeTab.url), cleanUrlsEnabled ? "Sent clean tab URL!" : "Sent tab URL!");
});

sendYtBtn.addEventListener("click", async () => {
  if (!activeTab?.id || !activeTab?.url) return;
  try {
    const [{ result: sec }] = await chrome.scripting.executeScript({
      target: { tabId: activeTab.id },
      func: () => {
        const v = document.querySelector("video");
        return v ? Math.floor(v.currentTime) : 0;
      }
    });
    const url = new URL(cleanUrl(activeTab.url));
    if (sec && sec > 0) url.searchParams.set("t", `${sec}s`);
    await sendText(url.toString(), `Sent video @ ${formatTime(sec)}!`);
  } catch {
    await sendText(cleanUrl(activeTab.url), "Sent video link!");
  }
});

back10Btn.addEventListener("click", () => skipVideo(-10));
fwd10Btn.addEventListener("click", () => skipVideo(10));

sendAllBtn.addEventListener("click", async () => {
  const tabs = await chrome.tabs.query({ currentWindow: true });
  const urls = tabs.map((t) => t.url).filter((u) => u && /^https?:\/\//i.test(u)).map(cleanUrl);
  if (urls.length === 0) return showToast("No web tabs found", true);
  await sendText(urls.join("\n"), `Sent ${urls.length} tab${urls.length > 1 ? "s" : ""} to phone!`);
});

copyAllBtn.addEventListener("click", async () => {
  const tabs = await chrome.tabs.query({ currentWindow: true });
  const urls = tabs.map((t) => t.url).filter((u) => u && /^https?:\/\//i.test(u)).map(cleanUrl);
  if (urls.length === 0) return showToast("No web tabs found", true);
  await navigator.clipboard.writeText(urls.join("\n"));
  showToast(`Copied ${urls.length} link${urls.length > 1 ? "s" : ""}!`);
});

mdBtn.addEventListener("click", async () => {
  if (!activeTab?.url) return showToast("No active tab", true);
  const md = `[${activeTab.title || "Link"}](${cleanUrl(activeTab.url)})`;
  await sendText(md, "Sent Markdown link!");
});

sendSelBtn.addEventListener("click", async () => {
  if (!activeTab?.id) return;
  try {
    const [{ result: selected }] = await chrome.scripting.executeScript({
      target: { tabId: activeTab.id },
      func: () => window.getSelection()?.toString() || ""
    });
    if (!selected || !selected.trim()) return showToast("Select text on the page first", true);
    await sendText(selected, "Sent selected text!");
  } catch {
    showToast("Cannot read selection here", true);
  }
});

reloadTabBtn.addEventListener("click", async () => {
  if (!activeTab?.id) return;
  await chrome.tabs.reload(activeTab.id);
  showToast("Tab reloaded");
});

qrBtn.addEventListener("click", () => {
  if (!activeTab?.url) return showToast("No active tab URL", true);
  const showing = !qrBox.classList.contains("hidden");
  if (showing) {
    qrBox.classList.add("hidden");
    qrBtn.textContent = "Show Tab QR";
    return;
  }
  qrImg.src = `${BRIDGE_URL}/api/ext/qr?text=${encodeURIComponent(cleanUrl(activeTab.url))}`;
  qrImg.onerror = () => showToast("Open MovoDesk on Windows for QR", true);
  qrBox.classList.remove("hidden");
  qrBtn.textContent = "Hide Tab QR";
});

muteTabBtn.addEventListener("click", async () => {
  if (!activeTab?.id) return;
  const nextMuted = !(activeTab.mutedInfo?.muted);
  const updated = await chrome.tabs.update(activeTab.id, { muted: nextMuted });
  activeTab = updated;
  muteTabBtn.textContent = nextMuted ? "Unmute Tab" : "Mute Tab";
  showToast(nextMuted ? "Tab muted" : "Tab unmuted");
});

playPauseBtn.addEventListener("click", async () => {
  if (!activeTab?.id) return;
  try {
    const [{ result: ok }] = await chrome.scripting.executeScript({
      target: { tabId: activeTab.id },
      func: () => {
        const m = document.querySelector("video, audio");
        if (!m) return false;
        if (m.paused) m.play(); else m.pause();
        return true;
      }
    });
    if (ok) showToast("Toggled play / pause");
    else showToast("No video/audio found", true);
  } catch {
    showToast("Cannot control media here", true);
  }
});

clipInput.addEventListener("keydown", (e) => {
  if (e.key === "Enter" && !e.shiftKey) {
    e.preventDefault();
    sendClipBtn.click();
  }
});

sendClipBtn.addEventListener("click", async () => {
  const txt = clipInput.value;
  await sendText(txt, "Sent text to phone!");
  if (txt.trim()) clipInput.value = "";
});

const shortcutsLink = document.getElementById("shortcutsLink");
if (shortcutsLink) {
  shortcutsLink.addEventListener("click", (e) => {
    e.preventDefault();
    const isEdge = /Edg\//.test(navigator.userAgent);
    const isBrave = !!navigator.brave;
    const url = isEdge
      ? "edge://extensions/shortcuts"
      : isBrave
        ? "brave://extensions/shortcuts"
        : "chrome://extensions/shortcuts";
    chrome.tabs.create({ url });
  });
}

init();
