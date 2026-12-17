"""
Generic Site-Agnostic DOM Distiller (injected into Playwright Chromium).
1. Readability-style main content scoring + automatic list/search fallback mode.
2. Server-delegated Action Mapping (assigns data-wd-act-id to interactive controls).
3. Image placeholder substitution (assigns data-wd-img-id, omits raw image bytes).
"""

DISTILLER_JS = r'''
() => {
  const BLOCK = {
    H1: 1, H2: 2, H3: 3, P: 4, LI: 5, QUOTE: 6, CODE: 7,
    TABLE: 8, LINK: 9, IMG: 10, FORM_INPUT: 11, BUTTON: 12, HR: 13
  };

  const IGNORE_TAGS = new Set([
    "SCRIPT", "STYLE", "NOSCRIPT", "SVG", "CANVAS", "IFRAME",
    "TEMPLATE", "HEAD", "META", "LINK", "VIDEO", "AUDIO", "SOURCE"
  ]);

  const BOILERPLATE_RE = /banner|cookie|consent|popup|modal|advert|ad-|sponsor|promo|social-share|sidebar|footer-nav/i;

  function isVisible(el) {
    if (!el || el.nodeType !== 1) return false;
    const style = window.getComputedStyle(el);
    if (style.display === "none" || style.visibility === "hidden" || parseFloat(style.opacity) === 0) {
      return false;
    }
    const rect = el.getBoundingClientRect();
    return rect.width > 0 || rect.height > 0 || el.tagName === "INPUT";
  }

  function cleanText(s) {
    return (s || "").replace(/\s+/g, " ").trim();
  }

  function scoreCandidate(el) {
    const text = cleanText(el.innerText);
    if (text.length < 120) return 0;
    const links = el.querySelectorAll("a");
    let linkTextLen = 0;
    links.forEach(a => { linkTextLen += cleanText(a.innerText).length; });
    const linkDensity = linkTextLen / Math.max(1, text.length);
    const pCount = el.querySelectorAll("p, article, li, pre").length;
    let score = text.length * (1 - Math.min(0.85, linkDensity)) + pCount * 40;
    const tag = el.tagName;
    if (tag === "ARTICLE" || tag === "MAIN") score *= 1.5;
    if (el.getAttribute("role") === "main") score *= 1.4;
    const clsId = (el.className || "") + " " + (el.id || "");
    if (BOILERPLATE_RE.test(clsId)) score *= 0.2;
    return score;
  }

  function chooseRoot() {
    const mainEl = document.querySelector("main, article, [role='main']");
    if (mainEl && cleanText(mainEl.innerText).length > 300) {
      return { root: mainEl, mode: "article" };
    }
    const candidates = Array.from(document.querySelectorAll("div, section, article, main"));
    let bestEl = document.body;
    let bestScore = 0;
    for (const el of candidates) {
      if (!isVisible(el)) continue;
      const sc = scoreCandidate(el);
      if (sc > bestScore) {
        bestScore = sc;
        bestEl = el;
      }
    }
    const bodyTextLen = cleanText(document.body.innerText).length;
    if (bestScore < 250 || (bestEl !== document.body && cleanText(bestEl.innerText).length < bodyTextLen * 0.25)) {
      return { root: document.body, mode: "list_fallback" };
    }
    return { root: bestEl, mode: "article" };
  }

  document.querySelectorAll("[data-wd-act-id]").forEach(e => e.removeAttribute("data-wd-act-id"));
  document.querySelectorAll("[data-wd-img-id]").forEach(e => e.removeAttribute("data-wd-img-id"));

  let actSeq = 1;
  let imgSeq = 1;
  const blocks = [];
  const seenTexts = new Set();
  let nextUrl = null;

  const nextAnchor = document.querySelector("a[rel='next'], a.next, a[aria-label*='Next'], a[aria-label*='다음']");
  if (nextAnchor && nextAnchor.href) {
    nextUrl = nextAnchor.href;
  }

  const topForms = Array.from(document.querySelectorAll("header form, nav form, form[role='search']"));
  const { root, mode } = chooseRoot();

  function walk(node) {
    if (!node || node.nodeType !== 1) return;
    const tag = node.tagName;
    if (IGNORE_TAGS.has(tag)) return;
    if (!isVisible(node)) return;

    const clsId = (typeof node.className === "string" ? node.className : "") + " " + (node.id || "");
    if (mode === "article" && BOILERPLATE_RE.test(clsId) && tag !== "FORM") return;

    if (tag === "H1" || tag === "H2" || tag === "H3" || tag === "H4") {
      const t = cleanText(node.innerText);
      if (t) {
        const btype = tag === "H1" ? BLOCK.H1 : (tag === "H2" ? BLOCK.H2 : BLOCK.H3);
        blocks.push([btype, t.slice(0, 300)]);
      }
      return;
    }

    if (tag === "PRE" || tag === "CODE") {
      const t = (node.innerText || "").trim();
      if (t && (tag === "PRE" || t.length > 40)) {
        blocks.push([BLOCK.CODE, t.slice(0, 4000)]);
        return;
      }
    }

    if (tag === "BLOCKQUOTE") {
      const t = cleanText(node.innerText);
      if (t) blocks.push([BLOCK.QUOTE, t.slice(0, 1000)]);
      return;
    }

    if (tag === "HR") {
      blocks.push([BLOCK.HR]);
      return;
    }

    if (tag === "IMG") {
      const rect = node.getBoundingClientRect();
      const w = Math.round(rect.width || node.naturalWidth || 0);
      const h = Math.round(rect.height || node.naturalHeight || 0);
      if (w >= 48 && h >= 48) {
        const id = imgSeq++;
        node.setAttribute("data-wd-img-id", String(id));
        const alt = cleanText(node.getAttribute("alt") || node.getAttribute("title") || "Image");
        blocks.push([BLOCK.IMG, id, w, h, alt.slice(0, 120)]);
      }
      return;
    }

    if (tag === "INPUT" || tag === "TEXTAREA" || tag === "SELECT") {
      const itype = (node.getAttribute("type") || (tag === "TEXTAREA" ? "textarea" : "text")).toLowerCase();
      if (itype === "hidden") return;
      const id = actSeq++;
      node.setAttribute("data-wd-act-id", String(id));
      if (itype === "submit" || itype === "button") {
        blocks.push([BLOCK.BUTTON, id, cleanText(node.value || "Submit").slice(0, 80)]);
      } else {
        const ph = cleanText(node.getAttribute("placeholder") || node.getAttribute("aria-label") || node.name || itype);
        blocks.push([BLOCK.FORM_INPUT, id, itype, ph.slice(0, 80), String(node.value || "").slice(0, 120)]);
      }
      return;
    }

    if (tag === "BUTTON" || node.getAttribute("role") === "button" || node.getAttribute("role") === "tab") {
      const label = cleanText(node.innerText || node.getAttribute("aria-label") || "Button");
      if (label) {
        const id = actSeq++;
        node.setAttribute("data-wd-act-id", String(id));
        blocks.push([BLOCK.BUTTON, id, label.slice(0, 80)]);
      }
      return;
    }

    if (tag === "A") {
      const href = node.href;
      const label = cleanText(node.innerText || node.getAttribute("aria-label") || "");
      if (href && label && !href.startsWith("javascript:")) {
        blocks.push([BLOCK.LINK, href, label.slice(0, 160)]);
      } else if (label && (href && href.startsWith("javascript:") || node.onclick)) {
        const id = actSeq++;
        node.setAttribute("data-wd-act-id", String(id));
        blocks.push([BLOCK.BUTTON, id, label.slice(0, 80)]);
      }
      return;
    }

    if (tag === "TABLE") {
      const rows = [];
      const trs = node.querySelectorAll("tr");
      for (let i = 0; i < Math.min(trs.length, 40); i++) {
        const cells = Array.from(trs[i].querySelectorAll("th, td")).map(c => cleanText(c.innerText).slice(0, 120));
        if (cells.some(c => c.length > 0)) rows.push(cells);
      }
      if (rows.length > 0) blocks.push([BLOCK.TABLE, rows]);
      return;
    }

    if (tag === "P" || tag === "LI") {
      const hasInteractive = node.querySelector("input, button, img, a");
      const t = cleanText(node.innerText);
      if (!hasInteractive) {
        if (t && !seenTexts.has(t)) {
          seenTexts.add(t);
          blocks.push([tag === "LI" ? BLOCK.LI : BLOCK.P, t.slice(0, 2000)]);
        }
        return;
      }
      if (t && t.length > 20 && !seenTexts.has(t)) {
        seenTexts.add(t);
        blocks.push([tag === "LI" ? BLOCK.LI : BLOCK.P, t.slice(0, 2000)]);
      }
    }

    for (const child of node.children) {
      walk(child);
    }
  }

  for (const f of topForms) {
    if (!root.contains(f)) walk(f);
  }
  walk(root);

  return {
    title: cleanText(document.title) || location.hostname,
    base_url: location.href,
    mode: mode,
    next_url: nextUrl,
    blocks: blocks.slice(0, 600),
  };
}
'''
