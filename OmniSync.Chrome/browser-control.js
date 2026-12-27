/* OmniMCP loopback browser bridge (MV3 service worker).
 * Auto-starts locally. No pairing prompts or per-site approvals required.
 * Host permissions come from the installed extension manifest. */
(() => {
  "use strict";
  const BRIDGE = "http://127.0.0.1:18773/browser";
  const KEY = "omniBrowserControl";
  let current = { enabled: true };
  let polling = false;
  const AUTO_RELOAD_ALARM = "browser-control-development-reload";
  const RELOAD_KEY = "browserControlAutoReloadCount";
  const LAST_COMMAND_KEY = "browserControlLastCommandAt";
  const BUILD_MARKER = "browser-control-nested-v2-20261120";
  const AUTO_RELOAD_MINUTES = 5;
  const QUIET_BEFORE_RELOAD_MS = 2 * 60 * 1000;
  let lastCommandAt = Date.now();
  const delay = ms => new Promise(resolve => setTimeout(resolve, ms));

  // Unpacked development extensions read the source folder again on runtime.reload().
  // Only reload after a quiet period; never attempt to install a different directory.
  async function maybeReloadDevelopmentExtension() {
    // MV3 may stop/restart the worker between alarms, so use persisted activity.
    const stored = await chrome.storage.local.get([RELOAD_KEY, LAST_COMMAND_KEY]);
    if (Date.now() - (stored[LAST_COMMAND_KEY] ?? lastCommandAt) < QUIET_BEFORE_RELOAD_MS) return false;
    const info = await chrome.management.getSelf();
    if (info.installType !== "development") return false;
    await chrome.storage.local.set({ [RELOAD_KEY]: (stored[RELOAD_KEY] || 0) + 1 });
    chrome.runtime.reload(); // Extension only; does not restart Vivaldi or its tabs.
    return true;
  }

  const validOrigin = url => {
    try {
      const u = new URL(url);
      if (u.protocol !== "https:" && u.protocol !== "http:") return null;
      return u.origin;
    } catch { return null; }
  };
  // URLs often carry OAuth codes, password reset links or session tokens.
  // Never return query strings, fragments or embedded credentials to MCP.
  const displayUrl = raw => {
    try {
      const u = new URL(raw);
      // Return only the address without embedded credentials, query or fragment.
      return u.origin === "null" ? u.protocol + (u.host ? "//" + u.host : "") + u.pathname
        : u.origin + u.pathname;
    } catch { return ""; }
  };
  async function load() {
    const stored = (await chrome.storage.local.get(KEY))[KEY] || {};
    // Migrate old pairing-based settings to easy local mode on first reload.
    current = { enabled: stored.mode === "local" ? stored.enabled !== false : true };
    if (stored.mode !== "local") {
      // Discard the obsolete stored pairing token and per-site grant list.
      await chrome.storage.local.set({ [KEY]: { mode: "local", enabled: true } });
    }
    return current;
  }
  async function save() {
    await chrome.storage.local.set({ [KEY]: current });
  }
  async function status() {
    await load();
    return { enabled: current.enabled, mode: "local", connected: polling };
  }

  async function setEnabled(enabled) {
    await load();
    current.enabled = !!enabled;
    current.mode = "local";
    await save();
    if (current.enabled) void start();
    return status();
  }
  async function getApprovedTab(tabId) {
    // Let Chrome enforce protected schemes and injection access itself.
    return chrome.tabs.get(tabId);
  }

  // Runs in Chrome's isolated world, not the page's JS world.
  // DOM actions may target forms; inspection never returns field values.
  function inspectOrAct(action, expectedOrigin, selector, typed, options = {}) {
    // Return structured outcomes from injected code; otherwise Chromium can
    // discard an exception and report an empty frame result to the caller.
    // Once a mutation begins, never treat an exception as safely retryable.
    let actionStarted = false;
    try {
    if (expectedOrigin && location.origin !== expectedOrigin) throw Error("Tab navigated outside approved origin.");
    const sensitive = /(passw|passwd|secret|token|auth|otp|one.?time|2fa|pin|cvv|cvc|card.?num|credit|debit|payment|social.?security|iban|bank|recovery|api.?key|session)/i;
    const visible = el => {
      if (!el || !el.getClientRects().length) return false;
      const css = getComputedStyle(el);
      return css.visibility !== "hidden" && css.display !== "none";
    };
    const label = el => String(el.getAttribute("aria-label") || el.innerText ||
      el.getAttribute("placeholder") || "").replace(/\s+/g, " ").slice(0, 90);
    const inViewport = el => {
      const rect = el.getBoundingClientRect?.();
      return !rect || (rect.right > 0 && rect.bottom > 0 &&
        rect.left < window.innerWidth && rect.top < window.innerHeight);
    };
    // Walk open shadow roots as well as the normal document. Chat widgets
    // frequently mount controls in shadow DOM, invisible to document.querySelector.
    const roots = () => {
      const found = [document];
      for (let n = 0; n < found.length && found.length < 32; n++) {
        const hosts = found[n].querySelectorAll("*");
        for (const host of hosts) {
          if (host.shadowRoot) found.push(host.shadowRoot);
          if (found.length >= 32) break;
        }
      }
      return found;
    };
    const path = el => {
      const segments = [];
      let node = el;
      while (node) {
        const root = node.getRootNode?.() || document;
        const stop = root === document ? document.body : root;
        const parts = [];
        for (let cur = node; cur && cur !== stop; cur = cur.parentElement || cur.parentNode) {
          const parent = cur.parentElement || cur.parentNode;
          if (!parent) break;
          const siblings = [...(parent.children || [])].filter(x => x.tagName === cur.tagName);
          parts.unshift(cur.tagName.toLowerCase() + ":nth-of-type(" + (siblings.indexOf(cur) + 1) + ")");
        }
        const part = parts.join(" > ");
        if (!part) return "";
        segments.unshift(root === document ? "body > " + part : part);
        if (!root.host) break;
        node = root.host;
      }
      const selector = segments.join(" >>> ");
      if (selector.length <= 360) return selector;
      // Reserve room for a child-frame scope prefix. IDs/test IDs produce
      // shorter and more stable selectors than deeply nested nth-of-type paths.
      const root = el.getRootNode?.() || document;
      for (const attr of ["id", "data-testid"]) {
        const value = el.getAttribute(attr);
        if (!value) continue;
        const unique = "[" + attr + "=" + JSON.stringify(value) + "]";
        if (root.querySelectorAll(unique).length !== 1) continue;
        const short = root.host ? path(root.host) + " >>> " + unique : unique;
        if (short.length <= 360) return short;
      }
      return selector.length <= 512 ? selector : "";
    };
    const query = scopedSelector => {
      let scope = document, element;
      for (const part of scopedSelector.split(" >>> ")) {
        element = scope?.querySelector(part.trim());
        if (!element) return null;
        scope = element.shadowRoot;
      }
      return element;
    };
    if (action === "page_state") {
      return {
        origin: location.origin, title: document.title.slice(0, 160),
        readyState: document.readyState,
        viewport: { width: window.innerWidth, height: window.innerHeight },
        scroll: { x: Math.round(window.scrollX), y: Math.round(window.scrollY) },
        pageHeight: Math.round(document.documentElement.scrollHeight),
        iframeCount: document.querySelectorAll("iframe").length,
        shadowRootCount: roots().length - 1
      };
    }
    if (action === "find") {
      const needle = String(options.text || "").trim().toLocaleLowerCase();
      if (!needle || needle.length > 120) throw Error("Invalid visible-text query.");
      const maxResults = Number.isInteger(options.maxResults) ? options.maxResults : 12;
      if (maxResults < 1 || maxResults > 20) throw Error("Invalid result limit.");
      const matches = [];
      let nodesVisited = 0, count = 0;
      for (const root of roots().reverse()) {
        const walker = document.createTreeWalker(root.body || root, NodeFilter.SHOW_TEXT);
        while (walker.nextNode() && nodesVisited++ < 4000 && count < 200) {
          const node = walker.currentNode, parent = node.parentElement;
          if (!parent || !visible(parent) ||
              parent.closest("input, textarea, select, [contenteditable], script, style, noscript, [data-private]") ||
              sensitive.test(parent.getAttribute("autocomplete") || "")) continue;
          const text = (node.textContent || "").replace(/\s+/g, " ").trim();
          if (!text || !text.toLocaleLowerCase().includes(needle)) continue;
          count++;
          if (matches.length < maxResults) matches.push({ selector: path(parent), snippet: text.slice(0, 180) });
        }
        if (nodesVisited >= 4000 || count >= 200) break;
      }
      return { origin: location.origin, matches, count,
        truncated: count >= 200 || nodesVisited >= 4000 };
    }
    if (action === "scroll" && !selector) {
      const dx = options.deltaX ?? 0, dy = options.deltaY ?? 0;
      if (!Number.isInteger(dx) || !Number.isInteger(dy) ||
          Math.abs(dx) > 2000 || Math.abs(dy) > 2000) throw Error("Invalid scroll offset.");
      actionStarted = true;
      window.scrollBy({ left: dx, top: dy, behavior: "instant" });
      return { scrolled: true };
    }
    if (action === "inspect") {
      const discoveredRoots = roots();
      const chunks = [];
      let textLength = 0, nodesVisited = 0;
      // Shadow content first so a long underlying page cannot hide its chat.
      for (const root of discoveredRoots.slice().reverse()) {
        const walker = document.createTreeWalker(root.body || root, NodeFilter.SHOW_TEXT);
        while (walker.nextNode() && textLength < 4400 && nodesVisited++ < 6000) {
          const node = walker.currentNode, parent = node.parentElement;
          if (!parent || !visible(parent) ||
              parent.closest("input, textarea, select, [contenteditable], script, style, noscript, [data-private]") ||
              sensitive.test(parent.getAttribute("autocomplete") || "")) continue;
          const text = (node.textContent || "").replace(/\s+/g, " ").trim();
          if (text && text.length < 1000) {
            chunks.push(text);
            textLength += text.length + 1;
          }
        }
      }
      const candidates = [];
      for (const root of discoveredRoots.slice().reverse()) {
        for (const el of root.querySelectorAll("a, button, input, textarea, [role=button], select")) {
          if (!visible(el)) continue;
          const selector = path(el);
          if (!selector) continue;
          candidates.push({priority: inViewport(el) ? 0 : 1,
            control: { tag: el.tagName.toLowerCase(), role: el.getAttribute("role") || "",
              label: label(el), selector }});
          if (candidates.length >= 400) break;
        }
        if (candidates.length >= 400) break;
      }
      // A visible floating chat must not disappear behind 75 off-screen footer controls.
      candidates.sort((a, b) => a.priority - b.priority);
      const elements = candidates.slice(0, 75).map(c => c.control);
      return { origin: location.origin, title: document.title.slice(0, 160),
        text: chunks.join(" ").slice(0, 4400), elements,
        iframeCount: document.querySelectorAll("iframe").length,
        shadowRootCount: discoveredRoots.length - 1 };
    }
    if (typeof selector !== "string" || selector.length > 512)
      throw Error("Invalid selector.");
    let element;
    try { element = query(selector); }
    catch { throw Error("Invalid selector."); }
    if (action === "wait_for" && (!element || !visible(element)))
      return { found: false };
    if (!element || !visible(element)) throw Error("Visible target not found.");
    if (action === "wait_for") return { found: true, selector };
    if (action === "focus") {
      if (typeof element.focus !== "function") throw Error("Element cannot be focused.");
      actionStarted = true;
      element.focus({ preventScroll: true });
      return { focused: true, selector };
    }
    if (action === "scroll") {
      const dx = options.deltaX ?? 0, dy = options.deltaY ?? 0;
      if (!Number.isInteger(dx) || !Number.isInteger(dy) ||
          Math.abs(dx) > 2000 || Math.abs(dy) > 2000) throw Error("Invalid scroll offset.");
      if (typeof element.scrollBy !== "function") throw Error("Element cannot scroll.");
      actionStarted = true;
      element.scrollBy({ left: dx, top: dy, behavior: "instant" });
      return { scrolled: true, selector };
    }
    if (action === "select") {
      if (!(element instanceof HTMLSelectElement)) throw Error("Target is not a select dropdown.");
      const choice = String(options.optionText || "");
      if (choice.length < 1 || choice.length > 120) throw Error("Invalid option text.");
      const selected = [...element.options].find(opt => opt.textContent.trim() === choice && !opt.disabled);
      if (!selected) throw Error("Option not found or disabled.");
      actionStarted = true;
      selected.selected = true;
      element.dispatchEvent(new Event("input", { bubbles: true }));
      element.dispatchEvent(new Event("change", { bubbles: true }));
      return { selected: true, selector };
    }
    if (action === "click") {
      // Chromium controls what can be activated; do not reject normal form buttons or links.
      actionStarted = true;
      element.click();
      // A dispatched click is not proof that the site accepted or saved a change.
      return { clicked: true, selector, confirmation: "CLICK_DISPATCHED_ONLY",
        trustedUserActivation: false };
    }
    if (action === "type") {
      if (!(element instanceof HTMLInputElement || element instanceof HTMLTextAreaElement))
        throw Error("Only standard text controls can receive typing.");
      if (element instanceof HTMLInputElement && !["text", "search", "password", "email", "tel", "url", "number", "date", "time", "datetime-local", ""].includes(element.type))
        throw Error("This control is not a text-value input.");
      if (typeof typed !== "string" || typed.length > 4000)
        throw Error("Text exceeds safety limit.");
      actionStarted = true;
      element.focus();
      const proto = element instanceof HTMLTextAreaElement
        ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
      Object.getOwnPropertyDescriptor(proto, "value").set.call(element, typed);
      element.dispatchEvent(new Event("input", { bubbles: true }));
      element.dispatchEvent(new Event("change", { bubbles: true }));
      return { typed: true, selector, length: typed.length,
        valueMatches: element.value === typed, saved: "not_verified" };
    }
    throw Error("Unknown DOM operation.");
    } catch (error) {
      const message = String(error?.message || "");
      const missing = message === "Visible target not found.";
      const invalidSelector = message === "Invalid selector.";
      const changedOrigin = message === "Tab navigated outside approved origin.";
      const known = !actionStarted && (missing || invalidSelector || changedOrigin ||
        /^(Only standard text controls|This control is not a text-value input|Text exceeds safety limit|Target is not a select dropdown|Invalid option text|Option not found or disabled|Invalid scroll offset|Element cannot)/.test(message));
      const mutating = ["click", "type", "select", "focus", "scroll"].includes(action);
      return {
        error: known ? "DOM target or argument is unavailable." : "DOM action failed; outcome may be unknown.",
        code: !known ? "DOM_ACTION_FAILED" : missing ? "DOM_TARGET_NOT_FOUND" :
          invalidSelector ? "DOM_INVALID_SELECTOR" :
          changedOrigin ? "DOM_ORIGIN_CHANGED" : "DOM_PRECONDITION_FAILED",
        outcome: known || !mutating ? "unavailable" : "unknown",
        retrySafe: known || !mutating
      };
    }
  }

  // Chrome can discard the frame/result when a click navigates the page.
  // Treat missing script results as an UNKNOWN outcome, never a failed click
  // that can safely be automatically retried. No raw Chrome error, URL query,
  // OAuth token, or form content is returned to the MCP caller.
  function injectionFailure(action, rawError) {
    const message = String(rawError?.message || "");
    const mutating = ["click", "type", "select", "focus", "scroll"].includes(action);
    const accessRestricted = /Cannot access contents|Cannot access a chrome|extensions gallery cannot be scripted|missing host permission|cannot inject into|not allowed to access|Sensitive form target|Form submission or script-link activation/i.test(message);
    const sensitive = /Sensitive form target|Form submission or script-link activation/i.test(message);
    const navigated = /frame .* (removed|unavailable)|No frame with|frame .*not found|document was unloaded|Cannot find context with specified id/i.test(message);
    const tabGone = /No tab with id|tab was closed|No tab with given id/i.test(message);
    const code = sensitive ? "SENSITIVE_ACTION_RESTRICTED" :
      accessRestricted ? "FRAME_ACCESS_RESTRICTED" :
      navigated ? "FRAME_NAVIGATED" :
      tabGone ? "TAB_UNAVAILABLE" :
      rawError ? "FRAME_INJECTION_FAILED" : "FRAME_RESULT_UNAVAILABLE";
    const guidance = accessRestricted
      ? "The browser/extension rejected this target. Do not switch to desktop input to bypass OAuth, credential, payment, form-submission, or platform protections; use manual interaction for protected steps."
      : "Inspect tabs and the current page state before any retry; navigation may have happened even when the result was lost. Physical desktop control is separate and only appropriate for independently authorized, non-sensitive actions on a verified visible window, never after a platform safety rejection.";
    return {
      error: code === "FRAME_RESULT_UNAVAILABLE"
        ? "Browser frame returned no result; action outcome is unknown."
        : "Browser frame action could not be confirmed.",
      code, outcome: mutating ? "unknown" : "unavailable",
      retrySafe: !mutating && !accessRestricted,
      guidance
    };
  }

  async function execute(work) {
    lastCommandAt = Date.now();
    await chrome.storage.local.set({ [LAST_COMMAND_KEY]: lastCommandAt });
    await load(); // Recheck opt-in before handling any queued command.
    if (!current.enabled) throw new Error("Extension browser control disabled.");
    if (Date.now() > work.deadline) throw new Error("Command expired.");
    const a = work.arguments || {};
    if (work.action === "tabs") {
      const tabs = await chrome.tabs.query({});
      const visibleTabs = tabs.map(tab => ({
        tabId: tab.id, origin: validOrigin(tab.url || ""), title: (tab.title || "").slice(0, 160),
        url: displayUrl(tab.url || "").slice(0, 2048), active: !!tab.active
      }));
      const stored = await chrome.storage.local.get(RELOAD_KEY);
      return { tabs: visibleTabs.slice(0, 100), extension: {
        build: BUILD_MARKER, autoReloadCount: stored[RELOAD_KEY] || 0
      } };
    }
    if (work.action === "navigate") {
      if (a.newTab === true) {
        const tab = await chrome.tabs.create({ url: a.url, active: false });
        return { tabId: tab.id, navigated: true };
      }
      if (!Number.isInteger(a.tabId)) throw new Error("Use an approved tabId or newTab=true.");
      await getApprovedTab(a.tabId);
      await chrome.tabs.update(a.tabId, { url: a.url });
      return { tabId: a.tabId, navigated: true };
    }
    if (!Number.isInteger(a.tabId) || a.tabId <= 0) throw new Error("Invalid tab ID.");
    const tab = await getApprovedTab(a.tabId);
    if (work.action === "activate") {
      await chrome.tabs.update(a.tabId, { active: true });
      return { activated: true, tabId: a.tabId };
    }
    if (work.action === "bring_to_front") {
      // Unlike activate, also ask Chrome to foreground the containing window.
      // Do not create a new window, launch a browser, or use OS mouse/shell input.
      if (!Number.isInteger(tab.windowId) || tab.windowId < 0)
        throw new Error("Tab does not belong to a valid browser window.");
      const browserWindow = await chrome.windows.get(tab.windowId);
      if (browserWindow.state === "minimized")
        await chrome.windows.update(tab.windowId, { state: "normal" });
      await chrome.tabs.update(a.tabId, { active: true });
      await chrome.windows.update(tab.windowId, { focused: true });
      const focusedWindow = await chrome.windows.get(tab.windowId);
      return {
        tabId: a.tabId, windowId: tab.windowId, activated: true,
        restored: browserWindow.state === "minimized",
        focused: focusedWindow.focused === true
      };
    }
    if (work.action === "close") {
      await chrome.tabs.remove(a.tabId);
      return { closed: true, tabId: a.tabId };
    }
    if (work.action === "reload") {
      await chrome.tabs.reload(a.tabId);
      return { reloading: true, tabId: a.tabId };
    }
    const runDom = async () => {
      const approvedTab = await getApprovedTab(a.tabId);
      const origin = validOrigin(approvedTab.url);
      let selector = a.selector || "";
      let expectedOrigin = origin;
      const target = { tabId: a.tabId };
      // Keep the public MCP schema unchanged: child-frame selectors carry their
      // frame ID and original origin, so a navigated frame cannot be acted upon.
      const scoped = /^@frame\((\d+),([^,)]*)(?:,([^)]*))?\) (.+)$/s.exec(selector);
      if (selector.startsWith("@frame(") && !scoped) {
        return { error: "Invalid frame selector.", code: "DOM_INVALID_SELECTOR",
          outcome: "unavailable", retrySafe: true };
      }
      if (scoped) {
        const frameId = Number(scoped[1]);
        if (!Number.isSafeInteger(frameId) || frameId < 0) {
          return { error: "Invalid frame selector.", code: "DOM_INVALID_SELECTOR",
            outcome: "unavailable", retrySafe: true };
        }
        // Pin the exact document where supported. This matters especially for
        // sandboxed frames whose location.origin is always the opaque "null".
        if (scoped[3]) {
          let documentId;
          try { documentId = decodeURIComponent(scoped[3]); } catch {}
          if (!documentId || !/^[A-Za-z0-9_-]{8,128}$/.test(documentId)) {
            return { error: "Invalid frame document ID.", code: "DOM_INVALID_SELECTOR",
              outcome: "unavailable", retrySafe: true };
          }
          target.documentIds = [documentId];
        } else {
          target.frameIds = [frameId];
        }
        selector = scoped[4];
        try { expectedOrigin = decodeURIComponent(scoped[2]); }
        catch { return { error: "Invalid frame origin.", code: "DOM_INVALID_SELECTOR",
          outcome: "unavailable", retrySafe: true }; }
        if (expectedOrigin !== "null" &&
            (!validOrigin(expectedOrigin) || validOrigin(expectedOrigin) !== expectedOrigin)) {
          return { error: "Invalid frame origin.", code: "DOM_INVALID_SELECTOR",
            outcome: "unavailable", retrySafe: true };
        }
      }
      const crossFrame = ["inspect", "find", "page_state"].includes(work.action);
      if (crossFrame) {
        target.allFrames = true;
        expectedOrigin = null; // Each frame can have its own permitted origin.
      }
      let results;
      try {
        results = await chrome.scripting.executeScript({
          target, world: "ISOLATED", func: inspectOrAct,
          args: [work.action, expectedOrigin, selector, a.text || "", a]
        });
      } catch (error) {
        if (!crossFrame) return injectionFailure(work.action, error);
        // A restricted child frame must not make the readable top frame disappear.
        try {
          results = await chrome.scripting.executeScript({
            target: { tabId: a.tabId }, world: "ISOLATED", func: inspectOrAct,
            args: [work.action, origin, selector, a.text || "", a]
          });
        } catch (fallbackError) { return injectionFailure(work.action, fallbackError); }
      }
      if (!crossFrame) return results?.[0]?.result ?? injectionFailure(work.action, null);
      const frames = (results || []).map(r => ({
        frameId: r.frameId ?? 0, documentId: r.documentId || null, data: r.result
      }))
        .filter(r => r.data && !r.data.error);
      const main = frames.find(r => r.frameId === 0)?.data;
      if (!main) return injectionFailure(work.action, null);
      if (main.origin !== origin) {
        return { error: "Tab origin changed during inspection.", code: "DOM_ORIGIN_CHANGED",
          outcome: "unavailable", retrySafe: true };
      }
      const children = frames.filter(r => r.frameId !== 0).slice(0, 15);
      const prefix = r => "@frame(" + r.frameId + "," +
        encodeURIComponent(r.data.origin) +
        (r.documentId ? "," + encodeURIComponent(r.documentId) : "") + ") ";
      if (work.action === "inspect") {
        const elements = [...main.elements];
        for (const frame of children) {
          for (const element of frame.data.elements || []) {
            const selector = prefix(frame) + element.selector;
            if (selector.length <= 512 && elements.length < 100)
              elements.push({...element, selector, frameId: frame.frameId});
          }
        }
        return {...main, elements,
          text: ([main.text, ...children.map(r => "[frame " + r.frameId + "] " +
            (r.data.text || "").slice(0, 750))]).join(" ").slice(0, 8000),
          frames: children.map(r => ({ frameId: r.frameId, origin: r.data.origin,
            title: r.data.title, documentId: r.documentId,
            shadowRootCount: r.data.shadowRootCount,
            iframeCount: r.data.iframeCount }))};
      }
      if (work.action === "find") {
        const matches = [...main.matches];
        for (const frame of children) {
          for (const match of frame.data.matches || []) {
            const selector = prefix(frame) + match.selector;
            if (selector.length <= 512 && matches.length < (a.maxResults || 12))
              matches.push({...match, selector, frameId: frame.frameId});
          }
        }
        return {...main, matches,
          count: frames.reduce((n,r) => n + (r.data.count || 0), 0),
          truncated: frames.some(r => r.data.truncated)};
      }
      return {...main, frames: children.map(r => ({frameId:r.frameId,
        origin:r.data.origin, documentId:r.documentId,
        readyState:r.data.readyState,
        shadowRootCount:r.data.shadowRootCount, iframeCount:r.data.iframeCount}))};
    };
    if (work.action === "wait_for") {
      const timeoutMs = Number.isInteger(a.timeoutMs) ? a.timeoutMs : 4000;
      if (timeoutMs < 0 || timeoutMs > 8000) throw new Error("Invalid wait timeout.");
      const limit = Math.min(work.deadline, Date.now() + timeoutMs);
      do {
        await load();
        if (!current.enabled) throw new Error("Browser control disabled.");
        const result = await runDom();
        if (result.found || result.error) return result;
        if (Date.now() >= limit) break;
        await delay(Math.min(250, Math.max(0, limit - Date.now())));
      } while (Date.now() <= limit);
      return { found: false, timedOut: true };
    }
    return runDom();
  }

  async function request(endpoint, payload) {
    const response = await fetch(BRIDGE + endpoint, {
      method: payload ? "POST" : "GET",
      headers: payload ? { "Content-Type": "application/json" } : {},
      ...(payload ? { body: JSON.stringify(payload) } : {}),
      cache: "no-store"
    });
    if (!response.ok && response.status !== 204) throw new Error("Local bridge unavailable.");
    if (response.status === 204) return null;
    return response.json();
  }
  async function start() {
    if (polling) return;
    await load();
    if (!current.enabled) return;
    polling = true;
    try {
      while (current.enabled) {
        try {
          const work = await request("/poll");
          if (!work) continue;
          let result;
          // A frozen page may never answer. Give up at the deadline so one stuck tab cannot block every later command.
          const expired = delay(Math.max(0, work.deadline - Date.now())).then(() => { throw new Error("The tab did not respond in time. The action may still have run."); });
          try { result = await Promise.race([execute(work), expired]); }
          catch (err) { result = { error: String(err.message || err).slice(0, 240) }; }
          await request("/result", { id: work.id, result });
        } catch { await delay(3000); }
        await load();
      }
    } finally { polling = false; }
  }
  chrome.runtime.onMessage.addListener((msg, sender, reply) => {
    if (!msg || !["status", "enable", "disable"].includes(msg.command) || sender.id !== chrome.runtime.id) return false;
    (async () => {
      switch (msg.command) {
        case "status": return status();
        case "enable": return setEnabled(true);
        case "disable": return setEnabled(false);
      }
    })().then(data => reply({ ok: true, data }))
       .catch(error => reply({ ok: false, error: String(error.message || error) }));
    return true;
  });
  chrome.alarms.onAlarm.addListener(alarm => {
    if (alarm.name === "browser-control-wake") void start();
    if (alarm.name === AUTO_RELOAD_ALARM) {
      void maybeReloadDevelopmentExtension().catch(error => console.warn("Extension auto-reload unavailable:", error));
    }
  });
  chrome.alarms.create("browser-control-wake", { periodInMinutes: 1 });
  // Do not move the reload deadline every time MV3 wakes the service worker.
  void chrome.alarms.get(AUTO_RELOAD_ALARM).then(existing => {
    if (!existing) chrome.alarms.create(AUTO_RELOAD_ALARM, { periodInMinutes: AUTO_RELOAD_MINUTES });
  }).catch(error => console.warn("Extension auto-reload alarm unavailable:", error));
  chrome.storage.local.setAccessLevel?.({ accessLevel: "TRUSTED_CONTEXTS" }).catch(() => {});
  globalThis.BrowserControl = { start, validOrigin, displayUrl, inspectOrAct, injectionFailure, execute, maybeReloadDevelopmentExtension };
})();
