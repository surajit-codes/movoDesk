const BRIDGE_URL = "http://127.0.0.1:47651";

function cleanUrl(raw) {
  try {
    const u = new URL(raw);
    const junk = ["utm_source", "utm_medium", "utm_campaign", "utm_term", "utm_content", "fbclid", "gclid", "si", "igshid", "ref_src"];
    junk.forEach((p) => u.searchParams.delete(p));
    return u.toString();
  } catch {
    return raw;
  }
}

async function sendTextToPhone(text) {
  if (!text || !text.trim()) return { ok: false, error: "Nothing to send" };
  try {
    const res = await fetch(`${BRIDGE_URL}/api/ext/send-clip`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ text: text.trim() })
    });
    const data = await res.json().catch(() => ({}));
    return res.ok ? { ok: true, ...data } : { ok: false, error: data.error || `HTTP ${res.status}` };
  } catch {
    return { ok: false, error: "MovoDesk desktop app is not running" };
  }
}

async function sendFileUrlToPhone(url) {
  if (!url || !/^https?:\/\//i.test(url)) return { ok: false, error: "Invalid URL" };
  try {
    const res = await fetch(`${BRIDGE_URL}/api/ext/send-file-url`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ url })
    });
    const data = await res.json().catch(() => ({}));
    return res.ok ? { ok: true, ...data } : { ok: false, error: data.error || `HTTP ${res.status}` };
  } catch {
    return { ok: false, error: "MovoDesk desktop app is not running" };
  }
}

function setupContextMenus() {
  chrome.contextMenus.removeAll(() => {
    chrome.contextMenus.create({
      id: "movodesk-send-page",
      title: "Send page URL to Phone (MovoDesk)",
      contexts: ["page"]
    });
    chrome.contextMenus.create({
      id: "movodesk-send-link",
      title: "Send link to Phone (MovoDesk)",
      contexts: ["link"]
    });
    chrome.contextMenus.create({
      id: "movodesk-send-file",
      title: "Download File to Phone (MovoDesk)",
      contexts: ["link", "image"]
    });
    chrome.contextMenus.create({
      id: "movodesk-send-image",
      title: "Send Image URL to Phone (MovoDesk)",
      contexts: ["image"]
    });
    chrome.contextMenus.create({
      id: "movodesk-send-selection",
      title: "Send selected text to Phone (MovoDesk)",
      contexts: ["selection"]
    });
    chrome.contextMenus.create({
      id: "movodesk-search-selection",
      title: "Search \"%s\" on Phone (MovoDesk)",
      contexts: ["selection"]
    });
  });
}

chrome.runtime.onInstalled.addListener(setupContextMenus);
chrome.runtime.onStartup.addListener(setupContextMenus);

chrome.contextMenus.onClicked.addListener(async (info, tab) => {
  if (info.menuItemId === "movodesk-send-selection") {
    await sendTextToPhone(info.selectionText || "");
  } else if (info.menuItemId === "movodesk-search-selection") {
    const q = (info.selectionText || "").trim();
    if (q) await sendTextToPhone(`https://www.google.com/search?q=${encodeURIComponent(q)}`);
  } else if (info.menuItemId === "movodesk-send-image") {
    if (info.srcUrl) await sendTextToPhone(info.srcUrl);
  } else if (info.menuItemId === "movodesk-send-file") {
    const targetUrl = info.linkUrl || info.srcUrl || "";
    if (targetUrl) await sendFileUrlToPhone(targetUrl);
  } else if (info.menuItemId === "movodesk-send-link") {
    await sendTextToPhone(cleanUrl(info.linkUrl || ""));
  } else if (info.menuItemId === "movodesk-send-page") {
    await sendTextToPhone(cleanUrl(info.pageUrl || tab?.url || ""));
  }
});

async function runMediaCmdOnActiveTab(cmd) {
  const [tab] = await chrome.tabs.query({ active: true, currentWindow: true });
  if (!tab?.id) return;
  if (cmd === "mute") {
    await chrome.tabs.update(tab.id, { muted: !(tab.mutedInfo?.muted) });
    return;
  }
  try {
    await chrome.scripting.executeScript({
      target: { tabId: tab.id },
      args: [cmd],
      func: async (action) => {
        const m = document.querySelector("video, audio");
        if (!m) return;
        if (action === "playPause") {
          if (m.paused) m.play(); else m.pause();
        } else if (action === "back10") {
          m.currentTime = Math.max(0, m.currentTime - 10);
        } else if (action === "fwd10") {
          m.currentTime = m.currentTime + 10;
        } else if (action === "pip" && m.tagName === "VIDEO") {
          if (document.pictureInPictureElement) await document.exitPictureInPicture();
          else await m.requestPictureInPicture();
        }
      }
    });
  } catch {}
}

chrome.commands.onCommand.addListener(async (command) => {
  const [tab] = await chrome.tabs.query({ active: true, currentWindow: true });

  if (command === "send-current-tab") {
    if (tab?.url) await sendTextToPhone(cleanUrl(tab.url));
    return;
  }

  if (command === "send-youtube-time") {
    if (!tab?.id || !tab?.url) return;
    try {
      const [{ result: sec }] = await chrome.scripting.executeScript({
        target: { tabId: tab.id },
        func: () => {
          const v = document.querySelector("video");
          return v ? Math.floor(v.currentTime) : 0;
        }
      });
      const url = new URL(cleanUrl(tab.url));
      if (sec && sec > 0) url.searchParams.set("t", `${sec}s`);
      await sendTextToPhone(url.toString());
      return;
    } catch {}
    await sendTextToPhone(cleanUrl(tab.url));
    return;
  }

  if (command === "toggle-mute-tab") {
    await runMediaCmdOnActiveTab("mute");
    return;
  }

  if (command === "play-pause-media") {
    await runMediaCmdOnActiveTab("playPause");
    return;
  }

  if (command === "rewind-10s") {
    await runMediaCmdOnActiveTab("back10");
    return;
  }

  if (command === "forward-10s") {
    await runMediaCmdOnActiveTab("fwd10");
    return;
  }

  if (command === "toggle-pip") {
    await runMediaCmdOnActiveTab("pip");
    return;
  }

  if (command === "reload-tab") {
    if (tab?.id) await chrome.tabs.reload(tab.id);
    return;
  }

  if (command === "send-selection") {
    if (!tab?.id) return;
    try {
      const [{ result: sel }] = await chrome.scripting.executeScript({
        target: { tabId: tab.id },
        func: () => window.getSelection()?.toString() || ""
      });
      if (sel && sel.trim()) await sendTextToPhone(sel);
    } catch {}
    return;
  }

  if (command === "send-markdown") {
    if (tab?.url) await sendTextToPhone(`[${tab.title || "Link"}](${cleanUrl(tab.url)})`);
    return;
  }

  if (command === "send-all-tabs") {
    const tabs = await chrome.tabs.query({ currentWindow: true });
    const urls = tabs.map((t) => t.url).filter((u) => u && /^https?:\/\//i.test(u)).map(cleanUrl);
    if (urls.length > 0) await sendTextToPhone(urls.join("\n"));
  }
});

// Feature #11: Poll lightweight local command queue for Phone -> Browser media control
setInterval(async () => {
  try {
    const res = await fetch(`${BRIDGE_URL}/api/ext/poll-cmd`);
    if (!res.ok) return;
    const data = await res.json();
    if (data && data.cmd) {
      await runMediaCmdOnActiveTab(data.cmd);
    }
  } catch {}
}, 1800);
