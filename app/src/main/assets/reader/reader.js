// Loaded after Mozilla Readability in the extension's isolated world or a WebView IIFE.
// Return data only. Never navigate the page, replace its contents or fetch an article again.
function neoReadArticle(extract) {
    "use strict";
    const body = document.body;
    if (!body) return extract ? null : { textLen: 0, imgCount: 0, readable: false };

    const noise = "nav,aside,footer,form,button,dialog,iframe,video,audio,canvas,noscript,template," +
        "[role=navigation],[role=banner],[role=complementary],[role=dialog],[hidden],[aria-hidden=true]," +
        ".advertisement,.ads,.ad-banner,.related-posts,.share-buttons,.comments,#comments";
    const main = 'article,main,[role="main"],[itemprop="articleBody"]';
    const tidy = s => (s || "").replace(/\s+/g, " ").trim();
    const length = text => (text || "").replace(/\s/g, "").length;

    // Short CJK paragraphs often fall below a Western sentence-length threshold.
    // Multiple prose paragraphs count, but link directories and collection cards do not.
    function hasProse(root) {
        let score = 0, count = 0;
        const candidates = root.querySelectorAll("p,pre,blockquote");
        for (let i = 0; i < candidates.length && i < 600; i++) {
            const el = candidates[i];
            if (el.closest(noise) || el.closest("a,li") || el.querySelector("p,pre")) continue;
            const size = length(el.innerText || el.textContent);
            if (size < 25 || !el.getClientRects().length) continue;
            let linked = 0;
            for (const link of el.querySelectorAll("a")) linked += length(link.textContent);
            if (linked > size * .45) continue;
            score += size;
            count++;
            if (score >= 160 || (count >= 2 && score >= 90)) return true;
        }
        return false;
    }

    if (!extract) {
        const textLen = length(body.innerText);
        let imgCount = 0;
        for (const image of document.images) {
            const rect = image.getBoundingClientRect();
            if (rect.width >= 60 && rect.height >= 60) imgCount++;
        }
        const articles = body.querySelectorAll("article");
        const readable = textLen >= 100 && (articles.length > 1
            ? Array.from(articles).slice(0, 4).some(hasProse)
            : hasProse(body));
        return { textLen, imgCount, readable };
    }

    // The original image element, unlike the detached copy, already has decoded pixels.
    // Keep the existing source policy and skip unreadable or unloaded images.
    function thumbnail(img) {
        if (!img || !img.complete || img.naturalWidth < 90 || img.naturalHeight < 60) return "";
        try {
            const src = new URL(img.currentSrc || img.src, document.baseURI);
            if (src.origin !== location.origin && src.protocol !== "data:") return "";
            const canvas = document.createElement("canvas");
            const scale = Math.min(1, 960 / img.naturalWidth, 960 / img.naturalHeight);
            canvas.width = Math.round(img.naturalWidth * scale);
            canvas.height = Math.round(img.naturalHeight * scale);
            canvas.getContext("2d").drawImage(img, 0, 0, canvas.width, canvas.height);
            return canvas.toDataURL("image/jpeg", .78);
        } catch (_) { return ""; }
    }

    const maxElements = 45000;
    if (document.getElementsByTagName("*").length > maxElements) return null;
    const doc = document.cloneNode(true);
    const originals = document.images;
    Array.from(doc.images).forEach((img, i) => img.setAttribute("data-neo-index", String(i)));
    // Readability recognises inline hidden styles. Also check the live stylesheets,
    // since none of the page's CSS is active once the clone has been detached.
    const selector = "article,section,main,div,p,span,figure,blockquote,pre,h1,h2,h3,ul,ol";
    const live = body.querySelectorAll(selector);
    const copies = doc.body.querySelectorAll(selector);
    for (let i = 0; i < Math.min(live.length, copies.length); i++) {
        const style = getComputedStyle(live[i]);
        if (style.display === "none" || style.visibility === "hidden") copies[i].remove();
    }
    doc.querySelectorAll(noise + ",script:not([type='application/ld+json'])").forEach(el => el.remove());
    const heading = doc.querySelector("article h1,main h1") || doc.querySelector("h1");
    const title = tidy(heading && heading.textContent);
    const byline = tidy(doc.querySelector("[rel=author], [itemprop=author], .byline")?.textContent);
    const date = doc.querySelector("time[datetime]")?.getAttribute("datetime");
    const fallback = doc.querySelector(main)?.cloneNode(true);
    let article;
    try {
        article = new Readability(doc, {
            charThreshold: 160, maxElemsToParse: maxElements, serializer: node => node
        }).parse();
    } catch (_) { /* A short or malformed document may still have an explicit article. */ }
    const root = article?.content || fallback;
    if (!root) return null;
    const output = {
        title: (title || tidy(article?.title) || tidy(document.title)).slice(0, 500),
        byline: (tidy(article?.byline) || byline).slice(0, 300),
        published: (tidy(article?.publishedTime) || tidy(date)).slice(0, 120),
        site: tidy(article?.siteName).slice(0, 200), blocks: []
    };
    const encoder = new TextEncoder();
    const images = [];
    const blocks = output.blocks;
    let bytes = 0, prose = 0, linked = 0;
    let block;
    function flush() {
        if (!block) return;
        const b = block;
        block = null;
        b.text = b.text.trimEnd();
        if (!b.text || (b.kind === "heading" && b.text === output.title)) return;
        const size = encoder.encode(JSON.stringify(b)).length + 1;
        bytes += size;
        if (bytes > 920000 || blocks.length >= 3500) return;
        if (b.kind !== "heading" && b.kind !== "caption") {
            prose += b.text.length;
            for (const link of b.links) linked += link.end - link.start;
        }
        blocks.push(b);
    }
    function append(value, kind, url) {
        if (!value) return;
        if (kind !== "code") value = value.replace(/\s+/g, " ");
        if (kind !== "code" && (!block || /\s$/.test(block.text))) value = value.trimStart();
        if (!value) return;
        if (!block) block = { kind, text: "", links: [], image: "" };
        const start = block.text.length;
        block.text += value;
        if (url && value.trim() && block.links.length < 300) {
            const last = block.links[block.links.length - 1];
            const end = start + value.trimEnd().length;
            if (last?.url === url && last.end === start) last.end = end;
            else block.links.push({ start: start + value.length - value.trimStart().length, end, url });
        }
    }
    function linkUrl(href) {
        if (!href || href.length > 4096) return "";
        try {
            const url = new URL(href, document.baseURI);
            if (url.protocol === "http:" || url.protocol === "https:") return url.href;
        } catch (_) { /* Leave malformed links as plain text. */ }
        return "";
    }
    function walk(node, kind, url, depth) {
        if (depth > 120 || bytes > 920000 || blocks.length >= 3500) return;
        if (node.nodeType === 3) return append(node.textContent, kind, url);
        if (node.nodeType !== 1) return;
        const tag = node.tagName.toUpperCase();
        if (/^(SCRIPT|STYLE|SVG|TEMPLATE|NOSCRIPT|IFRAME|VIDEO|AUDIO|BUTTON|FORM|INPUT|TEXTAREA|SELECT)$/.test(tag)) return;
        if (tag === "IMG") {
            if (images.length < 10 && node.hasAttribute("data-neo-index")) {
                flush();
                const image = { kind: "image", text: tidy(node.alt).slice(0, 300), image: "", links: [] };
                images.push([image, originals[Number(node.getAttribute("data-neo-index"))]]);
                blocks.push(image);
            }
            return;
        }
        if (tag === "BR") {
            if (block) block.text += "\n";
            return;
        }
        if (tag === "A") url = linkUrl(node.getAttribute("href"));
        const paragraph = /^(P|DIV|SECTION|ARTICLE|MAIN|FIGURE|FIGCAPTION|H[1-6]|BLOCKQUOTE|PRE|LI|TR|DT|DD|HR)$/.test(tag);
        if (paragraph) flush();
        if (/^H[1-6]$/.test(tag)) kind = "heading";
        if (tag === "BLOCKQUOTE") kind = "quote";
        if (tag === "FIGCAPTION") kind = "caption";
        if (tag === "PRE") {
            append(node.textContent, "code", "");
            return flush();
        }
        if (tag === "TH" || tag === "TD") append("  ", kind, "");
        const first = blocks.length;
        if (tag === "LI") kind = "list";
        for (const child of node.childNodes) walk(child, kind, url, depth + 1);
        if (paragraph) flush();
        if (tag === "LI" && blocks[first]?.kind === "list") {
            const parent = node.parentElement;
            const prefix = parent.tagName === "OL"
                ? (parent.start + Array.prototype.indexOf.call(parent.children, node)) + ". " : "• ";
            blocks[first].text = prefix + blocks[first].text;
            for (const span of blocks[first].links) {
                span.start += prefix.length;
                span.end += prefix.length;
            }
        }
    }
    walk(root, "paragraph", "", 0);
    flush();
    if (prose < 80 || linked > prose * .55) return null;
    // Reserve space for the complete text before spending any budget on pictures.
    let remaining = 960000 - encoder.encode(JSON.stringify(output)).length;
    for (const [b, img] of images) {
        if (remaining < 1024) break;
        const data = thumbnail(img);
        if (data && data.length <= remaining) {
            b.image = data;
            remaining -= data.length;
        }
    }
    output.blocks = blocks.filter(b => b.kind !== "image" || b.image);
    return output;
}
