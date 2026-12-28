// GeckoView gives each top-level document its own native port. No page messages.
(() => {
  let active = null;
  function connect() {
    if (active) return;
    const port = browser.runtime.connectNative("neoReader");
    active = port;
    port.onDisconnect.addListener(() => {
      if (active === port) active = null;
    });
    port.onMessage.addListener(({ id, url, extract }) => {
      if (port !== active) return;
      let result = null;
      try {
        // Gecko's displaySpec may contain an internationalized host.
        if (new URL(url).href === location.href) {
          const article = neoReadArticle(extract === true);
          if (article) result = JSON.stringify(article);
        }
      } catch (_) {
        // An unsupported document must still complete the request.
      }
      port.postMessage({ id, result });
    });
  }
  window.addEventListener("pagehide", () => {
    active?.disconnect();
    active = null;
  });
  // A document restored from the back/forward cache keeps its scripts.
  window.addEventListener("pageshow", connect);
  connect();
})();
