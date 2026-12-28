(function () {
    "use strict";

    // All matched rules for one extension in this document share callbacks and listeners.
    const contentApis = new Map();
    const injectedRules = new Set();
    window.__neoBeginContentRule = function (ruleKey) {
        if (injectedRules.has(ruleKey)) return false;
        injectedRules.add(ruleKey);
        return true;
    };

    function createWebExtApi(meta, nativeRef, secretToken) {
        if (!nativeRef || !meta || !meta.extId) {
            return null;
        }

        const extId = meta.extId;
        const extUuid = meta.extUuid;
        const contextType = meta.contextType || "content"; // background | popup | options | content
        const tabId = typeof meta.tabId === "number" ? meta.tabId : -1;
        const contentKey = JSON.stringify([extId, extUuid, tabId]);
        if (contextType === "content" && contentApis.has(contentKey)) {
            return contentApis.get(contentKey);
        }
        const manifest = meta.manifest || {};
        const locales = meta.locales || {};
        const virtualOrigin = "https://" + extUuid + ".neo-ext.local";

        let nextReqId = 1;
        const pendingRequests = new Map();
        const localPorts = new Map();

        const eventListeners = new Map();
        // 阻塞型 webRequest 事件：同步收集监听器返回值（如 {cancel:true}），经 port 通道回传原生层
        const blockingEventMeta = new Map();
        let wrPort = null;
        let wrPortReady = false;
        const wrPending = new Map();
        let nextWrReqId = 1;

        function ensureWebRequestPort() {
            if (wrPort || typeof runtimeApi.connect !== "function") return;
            try {
                wrPort = runtimeApi.connect({ name: "neo-webrequest" });
                wrPort.onMessage.addListener((msg) => {
                    if (!msg || typeof msg !== "object") return;
                    if (msg.type === "wr-response" && msg.reqId) {
                        const resolve = wrPending.get(msg.reqId);
                        if (resolve) {
                            wrPending.delete(msg.reqId);
                            resolve(msg.result || null);
                        }
                    }
                });
                wrPort.onDisconnect.addListener(() => {
                    wrPort = null;
                    wrPortReady = false;
                    wrPending.forEach((resolve) => resolve(null));
                    wrPending.clear();
                });
                // 等 background 侧 onConnect 完成握手后再认为可用
                setTimeout(() => { wrPortReady = true; }, 300);
            } catch (_) { wrPort = null; }
        }

        function createEvent(name) {
            const set = new Set();
            eventListeners.set(name, set);
            const isBlockingWr = name.indexOf("webRequest.on") === 0;
            const evt = {
                addListener(fn, filter, opts) {
                    if (typeof fn === "function") {
                        set.add(fn);
                        if (isBlockingWr) {
                            blockingEventMeta.set(fn, { filter: filter || null, opts: opts || null, event: name });
                            ensureWebRequestPort();
                            notifyNativeWrFilters();
                        }
                    }
                },
                removeListener(fn) {
                    set.delete(fn);
                    if (blockingEventMeta.has(fn)) {
                        blockingEventMeta.delete(fn);
                        notifyNativeWrFilters();
                    }
                },
                hasListener(fn) {
                    return set.has(fn);
                },
                hasListeners() {
                    return set.size > 0;
                }
            };
            if (isBlockingWr) {
                evt._dispatchBlocking = function (detail) {
                    let cancel = false;
                    let redirectUrl = null;
                    for (const fn of Array.from(set)) {
                        try {
                            const res = fn(detail);
                            if (res && typeof res === "object") {
                                if (res.cancel === true) cancel = true;
                                if (typeof res.redirectUrl === "string" && res.redirectUrl) redirectUrl = res.redirectUrl;
                            }
                        } catch (_) {}
                    }
                    return { cancel: cancel, redirectUrl: redirectUrl };
                };
            }
            return evt;
        }

        function notifyNativeWrFilters() {
            if (!wrPort) return;
            try {
                const filters = [];
                blockingEventMeta.forEach((meta, fn) => {
                    filters.push({ filter: meta.filter, opts: meta.opts, event: meta.event });
                });
                wrPort.postMessage({ type: "wr-filters", filters: filters });
            } catch (_) {}
        }

        // background 侧对 webRequest filter 的简化预匹配（与原生 ExtensionUrlMatcher 语义一致），
        // 无 filter 时视为匹配所有请求
        function matchesWrFilter(detail, filter) {
            if (!filter) return true;
            const url = detail && detail.url ? String(detail.url) : "";
            if (!url) return false;
            let host = "";
            try { host = new URL(url).hostname.toLowerCase(); } catch (_) { return false; }
            if (filter.urls && Array.isArray(filter.urls) && filter.urls.length > 0) {
                let ok = false;
                for (const u of filter.urls) {
                    if (matchWrUrlSpec(url, host, String(u))) { ok = true; break; }
                }
                if (!ok) return false;
            }
            if (filter.initiator && Array.isArray(filter.initiator) && filter.initiator.length > 0) {
                // 简化处理：不过滤 initiator
            }
            if (filter.tabId !== undefined && filter.tabId !== null && filter.tabId >= 0 &&
                detail.tabId !== undefined && detail.tabId !== filter.tabId) {
                return false;
            }
            if (filter.types && Array.isArray(filter.types) && filter.types.length > 0 && detail.type) {
                if (filter.types.indexOf(detail.type) < 0) return false;
            }
            return true;
        }

        function matchWrUrlSpec(url, host, spec) {
            let s = String(spec || "").trim();
            if (!s || s === "<all_urls>") return true;
            // 简化版 urlFilter：支持 ||host、*通配、|前缀
            if (s.indexOf("||") === 0) {
                const rest = s.slice(2).replace(/\^+$/, "");
                const hp = rest.split("/")[0].split("^")[0];
                if (hp && !(host === hp || host.endsWith("." + hp))) return false;
                const pathPart = rest.indexOf("/") >= 0 ? "/" + rest.slice(rest.indexOf("/") + 1) : "";
                if (pathPart && url.toLowerCase().indexOf(pathPart.toLowerCase().replace(/\*/g, "")) < 0) return false;
                return true;
            }
            if (s.indexOf("*") >= 0) {
                const re = new RegExp("^" + s.split("*").map(escapeRegExpStr).join(".*") + "$", "i");
                return re.test(url);
            }
            return url.toLowerCase().indexOf(s.toLowerCase()) >= 0;
        }

        function escapeRegExpStr(s) {
            return s.replace(/[.+?^${}()[\]|\\]/g, "\\$&");
        }

        function emitEvent(name, args) {
            const set = eventListeners.get(name);
            if (!set || set.size === 0) return;
            for (const fn of Array.from(set)) {
                try {
                    fn.apply(null, args);
                } catch (e) {
                    logToNative("error", "Event " + name + " error: " + (e && e.stack ? e.stack : e));
                }
            }
        }

        function logToNative(level, message) {
            try {
                nativeRef.log(secretToken, extId, contextType, level, String(message));
            } catch (_) {}
        }

        const runtimeLastError = { current: null };

        function callNativeAsync(method, args, callback) {
            const reqId = nextReqId++;
            const promise = new Promise((resolve, reject) => {
                pendingRequests.set(reqId, { resolve, reject, callback });
                try {
                    nativeRef.callAsync(
                        reqId,
                        secretToken,
                        extId,
                        contextType,
                        tabId,
                        method,
                        JSON.stringify(args || {})
                    );
                } catch (err) {
                    pendingRequests.delete(reqId);
                    reject(err);
                }
            });

            if (typeof callback === "function") {
                promise.then(
                    (res) => {
                        runtimeLastError.current = null;
                        try { callback(res); } catch (e) { logToNative("error", e); }
                    },
                    (err) => {
                        runtimeLastError.current = { message: String(err && err.message ? err.message : err) };
                        try { callback(undefined); } catch (e) { logToNative("error", e); }
                        runtimeLastError.current = null;
                    }
                );
                return undefined;
            }
            return promise;
        }

        function splitCallback(args) {
            const arr = Array.from(args);
            let cb = null;
            if (arr.length > 0 && typeof arr[arr.length - 1] === "function") {
                cb = arr.pop();
            }
            return { args: arr, callback: cb };
        }

        function resolveWithCallback(value, cb) {
            if (typeof cb === "function") {
                try { cb(value); } catch (e) { logToNative("error", e); }
                return undefined;
            }
            return Promise.resolve(value);
        }

        function createPortObject(portId, portName, sender) {
            const portMsgListeners = new Set();
            const portDiscListeners = new Set();
            let disconnected = false;
            return {
                name: portName || "",
                sender: sender,
                postMessage(msg) {
                    if (disconnected) return;
                    callNativeAsync("port.postMessage", { portId: portId, message: msg });
                },
                disconnect() {
                    if (disconnected) return;
                    disconnected = true;
                    localPorts.delete(portId);
                    callNativeAsync("port.disconnect", { portId: portId });
                },
                onMessage: {
                    addListener(fn) { if (typeof fn === "function") portMsgListeners.add(fn); },
                    removeListener(fn) { portMsgListeners.delete(fn); },
                    hasListener(fn) { return portMsgListeners.has(fn); }
                },
                onDisconnect: {
                    addListener(fn) { if (typeof fn === "function") portDiscListeners.add(fn); },
                    removeListener(fn) { portDiscListeners.delete(fn); },
                    hasListener(fn) { return portDiscListeners.has(fn); }
                },
                _deliverMessage(msg) {
                    for (const fn of Array.from(portMsgListeners)) {
                        try { fn(msg, this); } catch (e) { logToNative("error", "port.onMessage error: " + e); }
                    }
                },
                _deliverDisconnect() {
                    if (disconnected) return;
                    disconnected = true;
                    localPorts.delete(portId);
                    for (const fn of Array.from(portDiscListeners)) {
                        try { fn(this); } catch (e) { logToNative("error", "port.onDisconnect error: " + e); }
                    }
                }
            };
        }

        function handleIncomingRuntimeMessage(payload) {
            const msgId = payload.msgId;
            const message = payload.message;
            const sender = payload.sender || { id: extId };
            const listeners = eventListeners.get("runtime.onMessage");
            if (!listeners || listeners.size === 0) {
                if (msgId) {
                    nativeRef.replyMessage(secretToken, msgId, JSON.stringify({ handled: false }));
                }
                return;
            }

            let responded = false;
            let asyncExpected = false;

            function sendResponse(resp) {
                if (responded) return;
                responded = true;
                if (msgId) {
                    try {
                        nativeRef.replyMessage(
                            secretToken,
                            msgId,
                            JSON.stringify({ handled: true, response: resp === undefined ? null : resp })
                        );
                    } catch (_) {}
                }
            }

            for (const fn of Array.from(listeners)) {
                try {
                    const ret = fn(message, sender, sendResponse);
                    if (ret === true) {
                        asyncExpected = true;
                    } else if (ret && typeof ret.then === "function") {
                        asyncExpected = true;
                        ret.then(
                            (val) => sendResponse(val),
                            (err) => {
                                logToNative("error", "onMessage promise rejected: " + err);
                                sendResponse(null);
                            }
                        );
                    }
                } catch (e) {
                    logToNative("error", "onMessage listener error: " + (e && e.stack ? e.stack : e));
                }
            }

            if (!asyncExpected && !responded && msgId) {
                Promise.resolve().then(() => {
                    if (!responded) {
                        nativeRef.replyMessage(secretToken, msgId, JSON.stringify({ handled: false }));
                    }
                });
            }
        }

        if (!window.__neoExtDispatchers) {
            window.__neoExtDispatchers = {};
        }
        window.__neoExtDispatchers[extId + ":" + contextType] = {
            onCallback(reqId, result, errorMsg) {
                const entry = pendingRequests.get(reqId);
                if (!entry) return;
                pendingRequests.delete(reqId);
                if (errorMsg) {
                    entry.reject(new Error(errorMsg));
                } else {
                    entry.resolve(result);
                }
            },
            onEvent(eventName, data) {
                if (eventName === "runtime.onMessage") {
                    handleIncomingRuntimeMessage(data);
                } else if (eventName === "runtime.onConnect") {
                    const portObj = createPortObject(data.portId, data.name || "", data.sender);
                    localPorts.set(data.portId, portObj);
                    if (contextType === "background" && data.name === "neo-webrequest") {
                        wrPort = portObj;
                        wrPortReady = true;
                    }
                    emitEvent("runtime.onConnect", [portObj]);
                } else if (eventName === "webRequest.dispatch") {
                    if (contextType === "background" && wrPort) {
                        const reqId = data.reqId;
                        const detail = data.detail || {};
                        let result = null;
                        try {
                            for (const [fn, meta] of Array.from(blockingEventMeta.entries())) {
                                // 只把请求派发给 onBeforeRequest 监听器（其它事件需要请求/响应上下文，此时不存在）
                                if (meta.event && meta.event !== "webRequest.onBeforeRequest") continue;
                                if (matchesWrFilter(detail, meta.filter)) {
                                    const res = fn(detail);
                                    if (res && typeof res === "object" && (res.cancel === true || typeof res.redirectUrl === "string")) {
                                        result = { cancel: res.cancel === true, redirectUrl: res.redirectUrl || null };
                                        break;
                                    }
                                }
                            }
                        } catch (e) {
                            result = null;
                            window.__neoWrErrCount = (window.__neoWrErrCount || 0) + 1;
                            if (window.__neoWrErrCount <= 5) {
                                logToNative("info", "wr-dispatch-err reqId=" + reqId + " :: " + (e && e.stack ? String(e.stack).split("\n").slice(0, 3).join(" | ") : e));
                            }
                        }
                        try {
                            wrPort.postMessage({ type: "wr-response", reqId: reqId, result: result });
                        } catch (_) {}
                    }
                } else if (eventName === "port.message") {
                    const p = localPorts.get(data.portId);
                    if (p) p._deliverMessage(data.message);
                } else if (eventName === "port.disconnect") {
                    const p = localPorts.get(data.portId);
                    if (p) p._deliverDisconnect();
                } else if (eventName === "storage.onChanged") {
                    const area = data.areaName || "local";
                    emitEvent("storage.onChanged", [data.changes || {}, area]);
                    emitEvent("storage." + area + ".onChanged", [data.changes || {}]);
                } else if (eventName === "tabs.onUpdated") {
                    emitEvent("tabs.onUpdated", [data.tabId, data.changeInfo || {}, data.tab || {}]);
                } else if (eventName === "tabs.onActivated") {
                    emitEvent("tabs.onActivated", [data]);
                } else if (eventName === "tabs.onCreated") {
                    emitEvent("tabs.onCreated", [data]);
                } else if (eventName === "tabs.onRemoved") {
                    emitEvent("tabs.onRemoved", [data.tabId, data.removeInfo || {}]);
                } else if (eventName === "webNavigation.onBeforeNavigate") {
                    emitEvent("webNavigation.onBeforeNavigate", [data]);
                } else if (eventName === "webNavigation.onCommitted") {
                    emitEvent("webNavigation.onCommitted", [data]);
                } else if (eventName === "webNavigation.onCompleted") {
                    emitEvent("webNavigation.onCompleted", [data]);
                } else if (eventName === "action.onClicked") {
                    emitEvent("action.onClicked", [data.tab || {}]);
                    emitEvent("browserAction.onClicked", [data.tab || {}]);
                } else if (eventName === "contextMenus.onClicked") {
                    emitEvent("contextMenus.onClicked", [data.info || {}, data.tab || {}]);
                    emitEvent("menus.onClicked", [data.info || {}, data.tab || {}]);
                } else if (eventName === "alarms.onAlarm") {
                    emitEvent("alarms.onAlarm", [data]);
                } else if (eventName === "runtime.onInstalled") {
                    emitEvent("runtime.onInstalled", [data]);
                } else if (eventName === "runtime.onStartup") {
                    emitEvent("runtime.onStartup", []);
                }
            }
        };

        function makeStorageArea(areaName) {
            return {
                get(keys, cb) {
                    let k = keys;
                    let callback = cb;
                    if (typeof keys === "function") {
                        callback = keys;
                        k = null;
                    }
                    if (areaName === "managed") {
                        return resolveWithCallback({}, callback);
                    }
                    return callNativeAsync("storage.get", { area: areaName, keys: k === undefined ? null : k }, callback);
                },
                set(items, cb) {
                    if (areaName === "managed") return resolveWithCallback(undefined, cb);
                    return callNativeAsync("storage.set", { area: areaName, items: items || {} }, cb);
                },
                remove(keys, cb) {
                    if (areaName === "managed") return resolveWithCallback(undefined, cb);
                    return callNativeAsync("storage.remove", { area: areaName, keys: keys }, cb);
                },
                clear(cb) {
                    if (areaName === "managed") return resolveWithCallback(undefined, cb);
                    return callNativeAsync("storage.clear", { area: areaName }, cb);
                },
                getBytesInUse(keys, cb) {
                    const p = splitCallback(arguments);
                    return resolveWithCallback(0, p.callback);
                },
                onChanged: createEvent("storage." + areaName + ".onChanged")
            };
        }

        function makeActionApi(prefix) {
            return {
                setBadgeText(details, cb) {
                    return callNativeAsync("action.setBadgeText", details || {}, cb);
                },
                getBadgeText(details, cb) {
                    const p = splitCallback(arguments);
                    return callNativeAsync("action.getBadgeText", p.args[0] || {}, p.callback);
                },
                setBadgeBackgroundColor(details, cb) {
                    return callNativeAsync("action.setBadgeBackgroundColor", details || {}, cb);
                },
                setBadgeTextColor(details, cb) {
                    return resolveWithCallback(undefined, cb);
                },
                setTitle(details, cb) {
                    return callNativeAsync("action.setTitle", details || {}, cb);
                },
                getTitle(details, cb) {
                    const p = splitCallback(arguments);
                    return resolveWithCallback(manifest.name || extId, p.callback);
                },
                setIcon(details, cb) {
                    return resolveWithCallback(undefined, cb);
                },
                setPopup(details, cb) {
                    return callNativeAsync("action.setPopup", details || {}, cb);
                },
                getPopup(details, cb) {
                    const p = splitCallback(arguments);
                    const popup = (manifest.action && manifest.action.default_popup) || (manifest.browser_action && manifest.browser_action.default_popup) || "";
                    return resolveWithCallback(popup ? runtimeApi.getURL(popup) : "", p.callback);
                },
                enable(tabIdArg, cb) {
                    const p = splitCallback(arguments);
                    return resolveWithCallback(undefined, p.callback);
                },
                disable(tabIdArg, cb) {
                    const p = splitCallback(arguments);
                    return resolveWithCallback(undefined, p.callback);
                },
                onClicked: createEvent(prefix + ".onClicked")
            };
        }

        const i18nApi = {
            getMessage(messageName, substitutions) {
                if (messageName === "@@extension_id") return extId;
                if (messageName === "@@ui_locale") return "zh_CN";
                let msg = locales[messageName];
                if (msg === undefined) return "";
                if (substitutions !== undefined && substitutions !== null) {
                    const subs = Array.isArray(substitutions) ? substitutions : [substitutions];
                    subs.forEach((s, idx) => {
                        msg = msg.replace(new RegExp("\\$" + (idx + 1), "g"), () => String(s));
                    });
                }
                return msg.replace(/\$\$/g, "$");
            },
            getUILanguage() {
                return "zh-CN";
            },
            getAcceptLanguages(cb) {
                return resolveWithCallback(["zh-CN", "zh", "en-US", "en"], cb);
            }
        };

        const runtimeApi = {
            id: extId,
            get lastError() {
                return runtimeLastError.current;
            },
            getURL(path) {
                const clean = String(path || "").replace(/^\/+/, "");
                return virtualOrigin + "/" + clean;
            },
            getManifest() {
                return JSON.parse(JSON.stringify(manifest));
            },
            sendMessage() {
                const p = splitCallback(arguments);
                let targetExtId = extId;
                let message = null;
                if (p.args.length >= 2 && typeof p.args[0] === "string") {
                    targetExtId = p.args[0];
                    message = p.args[1];
                } else if (p.args.length >= 1) {
                    message = p.args[0];
                }
                return callNativeAsync(
                    "runtime.sendMessage",
                    { targetExtId: targetExtId, message: message },
                    p.callback
                );
            },
            connect(connectInfo) {
                const portName = (connectInfo && connectInfo.name) || "";
                const portId = "port_" + Date.now() + "_" + (nextReqId++);
                const portObj = createPortObject(portId, portName, { id: extId });
                localPorts.set(portId, portObj);
                callNativeAsync("port.connect", { portId: portId, name: portName });
                return portObj;
            },
            openOptionsPage(cb) {
                return callNativeAsync("runtime.openOptionsPage", {}, cb);
            },
            reload() {
                callNativeAsync("runtime.reload", {});
            },
            setUninstallURL(url, cb) {
                return resolveWithCallback(undefined, cb);
            },
            getContexts(filter, cb) {
                const p = splitCallback(arguments);
                return resolveWithCallback([], p.callback);
            },
            getPlatformInfo(cb) {
                return resolveWithCallback({ os: "android", arch: "arm" }, cb);
            },
            getBrowserInfo(cb) {
                return resolveWithCallback({ name: "Firefox", vendor: "Mozilla", version: "133.0", buildID: "20261215" }, cb);
            },
            onMessage: createEvent("runtime.onMessage"),
            onConnect: createEvent("runtime.onConnect"),
            onInstalled: createEvent("runtime.onInstalled"),
            onStartup: createEvent("runtime.onStartup"),
            onUpdateAvailable: createEvent("runtime.onUpdateAvailable"),
            onSuspend: createEvent("runtime.onSuspend")
        };

        const tabsApi = {
            TAB_ID_NONE: -1,
            query(queryInfo, cb) {
                const p = splitCallback(arguments);
                return callNativeAsync("tabs.query", p.args[0] || {}, p.callback);
            },
            get(targetTabId, cb) {
                const p = splitCallback(arguments);
                return callNativeAsync("tabs.get", { tabId: p.args[0] }, p.callback);
            },
            getCurrent(cb) {
                return callNativeAsync("tabs.get", { tabId: tabId }, cb);
            },
            create(createProperties, cb) {
                const p = splitCallback(arguments);
                return callNativeAsync("tabs.create", p.args[0] || {}, p.callback);
            },
            update() {
                const p = splitCallback(arguments);
                let targetTabId = tabId;
                let updateProps = {};
                if (typeof p.args[0] === "number") {
                    targetTabId = p.args[0];
                    updateProps = p.args[1] || {};
                } else {
                    updateProps = p.args[0] || {};
                }
                return callNativeAsync("tabs.update", { tabId: targetTabId, props: updateProps }, p.callback);
            },
            remove(tabIds, cb) {
                const p = splitCallback(arguments);
                return callNativeAsync("tabs.remove", { tabIds: p.args[0] }, p.callback);
            },
            reload(targetTabId, reloadProps, cb) {
                const p = splitCallback(arguments);
                return callNativeAsync("tabs.reload", { tabId: p.args[0] || tabId }, p.callback);
            },
            sendMessage() {
                const p = splitCallback(arguments);
                const targetTabId = p.args[0];
                const message = p.args[1];
                return callNativeAsync("tabs.sendMessage", { tabId: targetTabId, message: message }, p.callback);
            },
            captureVisibleTab() {
                const p = splitCallback(arguments);
                return callNativeAsync("tabs.captureVisibleTab", {}, p.callback);
            },
            executeScript() {
                const p = splitCallback(arguments);
                let targetTabId = tabId;
                let details = {};
                if (typeof p.args[0] === "number") {
                    targetTabId = p.args[0];
                    details = p.args[1] || {};
                } else {
                    details = p.args[0] || {};
                }
                return callNativeAsync("tabs.executeScript", { tabId: targetTabId, details: details }, p.callback);
            },
            insertCSS() {
                const p = splitCallback(arguments);
                let targetTabId = tabId;
                let details = {};
                if (typeof p.args[0] === "number") {
                    targetTabId = p.args[0];
                    details = p.args[1] || {};
                } else {
                    details = p.args[0] || {};
                }
                return callNativeAsync("tabs.insertCSS", { tabId: targetTabId, details: details }, p.callback);
            },
            onUpdated: createEvent("tabs.onUpdated"),
            onActivated: createEvent("tabs.onActivated"),
            onRemoved: createEvent("tabs.onRemoved"),
            onCreated: createEvent("tabs.onCreated"),
            onReplaced: createEvent("tabs.onReplaced"),
            onHighlighted: createEvent("tabs.onHighlighted"),
            onMoved: createEvent("tabs.onMoved"),
            onAttached: createEvent("tabs.onAttached"),
            onDetached: createEvent("tabs.onDetached")
        };

        const windowsApi = {
            WINDOW_ID_NONE: -1,
            WINDOW_ID_CURRENT: -2,
            getCurrent(getInfo, cb) {
                const p = splitCallback(arguments);
                return resolveWithCallback({ id: 1, focused: true, type: "normal", incognito: false }, p.callback);
            },
            getLastFocused(getInfo, cb) {
                const p = splitCallback(arguments);
                return resolveWithCallback({ id: 1, focused: true, type: "normal", incognito: false }, p.callback);
            },
            getAll(getInfo, cb) {
                const p = splitCallback(arguments);
                return callNativeAsync("tabs.query", {}, (tabsList) => {
                    const win = { id: 1, focused: true, type: "normal", incognito: false, tabs: tabsList || [] };
                    if (p.callback) p.callback([win]);
                });
            },
            create(createData, cb) {
                const p = splitCallback(arguments);
                const data = p.args[0] || {};
                const url = Array.isArray(data.url) ? data.url[0] : (data.url || "neo://home");
                return callNativeAsync("tabs.create", { url: url, active: true }, (tab) => {
                    const win = { id: 1, focused: true, type: "normal", tabs: tab ? [tab] : [] };
                    if (p.callback) p.callback(win);
                });
            },
            update(windowId, updateInfo, cb) {
                const p = splitCallback(arguments);
                return resolveWithCallback({ id: 1, focused: true, type: "normal" }, p.callback);
            },
            remove(windowId, cb) {
                return resolveWithCallback(undefined, cb);
            },
            onCreated: createEvent("windows.onCreated"),
            onRemoved: createEvent("windows.onRemoved"),
            onFocusChanged: createEvent("windows.onFocusChanged")
        };

        const scriptingApi = {
            ExecutionWorld: { ISOLATED: "ISOLATED", MAIN: "MAIN" },
            executeScript(injection, cb) {
                // Functions disappear during JSON serialization. Serialize just the
                // callable and pass the arguments as data, without changing the caller's object.
                if (injection && typeof injection.func === "function") {
                    if (injection.files || injection.code) throw new TypeError("Provide only one script source");
                    const args = injection.args === undefined ? [] : injection.args;
                    if (!Array.isArray(args)) throw new TypeError("args must be an array");
                    let source = Function.prototype.toString.call(injection.func).trim();
                    if (/^(async\s+)?[\w$]+\s*\(/.test(source) && !/^(async\s+)?function\b/.test(source)
                        && !/^async\s*\(/.test(source)) {
                        // Method shorthand, e.g. { func(value) { return value; } }.
                        source = source.replace(/^(async\s+)?/, "$1function ");
                    }
                    const code = "(" + source + ")(..." + JSON.stringify(args) + ")";
                    return callNativeAsync("scripting.executeScript", { target: injection.target, code }, cb);
                }
                return callNativeAsync("scripting.executeScript", injection || {}, cb);
            },
            insertCSS(injection, cb) {
                return callNativeAsync("scripting.insertCSS", injection || {}, cb);
            },
            removeCSS(injection, cb) {
                return resolveWithCallback(undefined, cb);
            },
            registerContentScripts(scripts, cb) {
                return callNativeAsync("scripting.registerContentScripts", { scripts: scripts || [] }, cb);
            },
            unregisterContentScripts(filter, cb) {
                const p = splitCallback(arguments);
                return callNativeAsync("scripting.unregisterContentScripts", p.args[0] || {}, p.callback);
            },
            updateContentScripts(scripts, cb) {
                return callNativeAsync("scripting.registerContentScripts", { scripts: scripts || [] }, cb);
            },
            getRegisteredContentScripts(filter, cb) {
                const p = splitCallback(arguments);
                return callNativeAsync("scripting.getRegisteredContentScripts", p.args[0] || {}, p.callback);
            }
        };

        const contentScriptsApi = {
            register(contentScriptOptions) {
                const id = "fx_cs_" + Date.now() + "_" + Math.random().toString(36).slice(2, 7);
                const opts = Object.assign({}, contentScriptOptions, { id: id });
                return callNativeAsync("scripting.registerContentScripts", { scripts: [opts] }).then(() => ({
                    unregister() {
                        return callNativeAsync("scripting.unregisterContentScripts", { ids: [id] });
                    }
                }));
            }
        };

        const contextMenusApi = {
            create(createProperties, cb) {
                const id = (createProperties && createProperties.id) || ("menu_" + Date.now());
                const props = Object.assign({}, createProperties, { id: id });
                callNativeAsync("contextMenus.create", props, cb);
                return id;
            },
            update(id, updateProperties, cb) {
                const props = Object.assign({}, updateProperties, { id: id });
                return callNativeAsync("contextMenus.create", props, cb);
            },
            remove(menuItemId, cb) {
                return callNativeAsync("contextMenus.remove", { id: menuItemId }, cb);
            },
            removeAll(cb) {
                return callNativeAsync("contextMenus.removeAll", {}, cb);
            },
            onClicked: createEvent("contextMenus.onClicked")
        };

        const dnrApi = {
            MAX_NUMBER_OF_DYNAMIC_AND_UNSAFE_RULES: 30000,
            MAX_NUMBER_OF_ENABLED_STATIC_RULESETS: 50,
            GUARANTEED_MINIMUM_STATIC_RULES: 30000,
            RuleActionType: {
                BLOCK: "block",
                REDIRECT: "redirect",
                ALLOW: "allow",
                UPGRADE_SCHEME: "upgradeScheme",
                MODIFY_HEADERS: "modifyHeaders",
                ALLOW_ALL_REQUESTS: "allowAllRequests"
            },
            ResourceType: {
                MAIN_FRAME: "main_frame",
                SUB_FRAME: "sub_frame",
                STYLESHEET: "stylesheet",
                SCRIPT: "script",
                IMAGE: "image",
                FONT: "font",
                OBJECT: "object",
                XMLHTTPREQUEST: "xmlhttprequest",
                PING: "ping",
                MEDIA: "media",
                WEBSOCKET: "websocket",
                OTHER: "other"
            },
            updateDynamicRules(options, cb) {
                return callNativeAsync("dnr.updateDynamicRules", options || {}, cb);
            },
            getDynamicRules(filter, cb) {
                const p = splitCallback(arguments);
                return callNativeAsync("dnr.getDynamicRules", p.args[0] || {}, p.callback);
            },
            updateSessionRules(options, cb) {
                return callNativeAsync("dnr.updateDynamicRules", options || {}, cb);
            },
            getSessionRules(filter, cb) {
                const p = splitCallback(arguments);
                return callNativeAsync("dnr.getDynamicRules", p.args[0] || {}, p.callback);
            },
            updateEnabledRulesets(options, cb) {
                return resolveWithCallback(undefined, cb);
            },
            getEnabledRulesets(cb) {
                return resolveWithCallback([], cb);
            },
            getMatchedRules(filter, cb) {
                const p = splitCallback(arguments);
                return resolveWithCallback({ rulesMatchedInfo: [] }, p.callback);
            },
            setExtensionActionOptions(options, cb) {
                return resolveWithCallback(undefined, cb);
            },
            isRegexSupported(regexOptions, cb) {
                return resolveWithCallback({ isSupported: true }, cb);
            }
        };

        const webRequestApi = {
            MAX_HANDLER_BEHAVIOR_CHANGED_CALLS_PER_10_MINUTES: 20,
            handlerBehaviorChanged(cb) {
                return resolveWithCallback(undefined, cb);
            },
            onBeforeRequest: createEvent("webRequest.onBeforeRequest"),
            onBeforeSendHeaders: createEvent("webRequest.onBeforeSendHeaders"),
            onSendHeaders: createEvent("webRequest.onSendHeaders"),
            onHeadersReceived: createEvent("webRequest.onHeadersReceived"),
            onAuthRequired: createEvent("webRequest.onAuthRequired"),
            onBeforeRedirect: createEvent("webRequest.onBeforeRedirect"),
            onResponseStarted: createEvent("webRequest.onResponseStarted"),
            onCompleted: createEvent("webRequest.onCompleted"),
            onErrorOccurred: createEvent("webRequest.onErrorOccurred")
        };

        const webNavigationApi = {
            onBeforeNavigate: createEvent("webNavigation.onBeforeNavigate"),
            onCommitted: createEvent("webNavigation.onCommitted"),
            onDOMContentLoaded: createEvent("webNavigation.onDOMContentLoaded"),
            onCompleted: createEvent("webNavigation.onCompleted"),
            onErrorOccurred: createEvent("webNavigation.onErrorOccurred"),
            onHistoryStateUpdated: createEvent("webNavigation.onHistoryStateUpdated"),
            onReferenceFragmentUpdated: createEvent("webNavigation.onReferenceFragmentUpdated"),
            getFrame(details, cb) {
                return resolveWithCallback({ url: "", frameId: 0, parentFrameId: -1 }, cb);
            },
            getAllFrames(details, cb) {
                return resolveWithCallback([{ url: "", frameId: 0, parentFrameId: -1 }], cb);
            }
        };

        const cookiesApi = {
            get(details, cb) {
                return callNativeAsync("cookies.get", details || {}, cb);
            },
            getAll(details, cb) {
                return callNativeAsync("cookies.getAll", details || {}, cb);
            },
            set(details, cb) {
                return callNativeAsync("cookies.set", details || {}, cb);
            },
            remove(details, cb) {
                return callNativeAsync("cookies.remove", details || {}, cb);
            },
            getAllCookieStores(cb) {
                return callNativeAsync("cookies.getAllCookieStores", {}, cb);
            },
            onChanged: createEvent("cookies.onChanged")
        };

        const alarmsApi = {
            create(name, alarmInfo) {
                let n = name;
                let info = alarmInfo;
                if (typeof name === "object") {
                    info = name;
                    n = "";
                }
                callNativeAsync("alarms.create", { name: n || "", alarmInfo: info || {} });
            },
            get(name, cb) {
                const p = splitCallback(arguments);
                return callNativeAsync("alarms.get", { name: p.args[0] || "" }, p.callback);
            },
            getAll(cb) {
                return callNativeAsync("alarms.getAll", {}, cb);
            },
            clear(name, cb) {
                const p = splitCallback(arguments);
                return callNativeAsync("alarms.clear", { name: p.args[0] || "" }, p.callback);
            },
            clearAll(cb) {
                return callNativeAsync("alarms.clearAll", {}, cb);
            },
            onAlarm: createEvent("alarms.onAlarm")
        };

        const notificationsApi = {
            create() {
                const p = splitCallback(arguments);
                const opts = typeof p.args[0] === "string" ? p.args[1] : p.args[0];
                const id = typeof p.args[0] === "string" ? p.args[0] : ("notif_" + Date.now());
                return callNativeAsync("notifications.create", { id: id, options: opts || {} }, p.callback);
            },
            clear(id, cb) {
                return resolveWithCallback(true, cb);
            },
            onClicked: createEvent("notifications.onClicked"),
            onClosed: createEvent("notifications.onClosed")
        };

        const permissionsApi = {
            contains(perms, cb) {
                return resolveWithCallback(true, cb);
            },
            request(perms, cb) {
                return resolveWithCallback(true, cb);
            },
            remove(perms, cb) {
                return resolveWithCallback(true, cb);
            },
            getAll(cb) {
                const res = {
                    permissions: manifest.permissions || [],
                    origins: manifest.host_permissions || ["<all_urls>"]
                };
                return resolveWithCallback(res, cb);
            },
            onAdded: createEvent("permissions.onAdded"),
            onRemoved: createEvent("permissions.onRemoved")
        };

        const managementApi = {
            getSelf(cb) {
                return resolveWithCallback({
                    id: extId,
                    name: manifest.name || extId,
                    version: manifest.version || "1.0.0",
                    description: manifest.description || "",
                    enabled: true,
                    installType: "normal",
                    type: "extension",
                    mayDisable: true
                }, cb);
            }
        };

        const browsingDataApi = {
            remove(options, dataToRemove, cb) {
                return callNativeAsync("browsingData.remove", { options: options || {}, dataToRemove: dataToRemove || {} }, cb);
            },
            removeCookies(options, cb) {
                return callNativeAsync("browsingData.remove", { dataToRemove: { cookies: true } }, cb);
            },
            removeCache(options, cb) {
                return callNativeAsync("browsingData.remove", { dataToRemove: { cache: true } }, cb);
            },
            removeHistory(options, cb) {
                return resolveWithCallback(undefined, cb);
            }
        };

        function makePrivacySetting(defaultVal) {
            return {
                get(details, cb) {
                    const p = splitCallback(arguments);
                    return resolveWithCallback({ value: defaultVal, levelOfControl: "controllable_by_this_extension" }, p.callback);
                },
                set(details, cb) {
                    const p = splitCallback(arguments);
                    return resolveWithCallback(undefined, p.callback);
                },
                clear(details, cb) {
                    const p = splitCallback(arguments);
                    return resolveWithCallback(undefined, p.callback);
                },
                onChange: createEvent("privacy.onChange." + Math.random())
            };
        }

        const privacyApi = {
            network: {
                networkPredictionEnabled: makePrivacySetting(true),
                webRTCIPHandlingPolicy: makePrivacySetting("default"),
                peerConnectionEnabled: makePrivacySetting(true)
            },
            services: {
                autofillEnabled: makePrivacySetting(true),
                searchSuggestEnabled: makePrivacySetting(true)
            },
            websites: {
                hyperlinkAuditingEnabled: makePrivacySetting(true),
                referrersEnabled: makePrivacySetting(true),
                doNotTrackEnabled: makePrivacySetting(false),
                firstPartyIsolate: makePrivacySetting(false),
                resistFingerprinting: makePrivacySetting(false),
                trackingProtectionMode: makePrivacySetting("always")
            }
        };

        const api = {
            runtime: runtimeApi,
            storage: {
                local: makeStorageArea("local"),
                sync: makeStorageArea("sync"),
                session: makeStorageArea("session"),
                managed: makeStorageArea("managed"),
                onChanged: createEvent("storage.onChanged")
            },
            i18n: i18nApi,
            tabs: tabsApi,
            windows: windowsApi,
            scripting: scriptingApi,
            contentScripts: contentScriptsApi,
            action: makeActionApi("action"),
            browserAction: makeActionApi("browserAction"),
            pageAction: makeActionApi("pageAction"),
            contextMenus: contextMenusApi,
            menus: contextMenusApi,
            declarativeNetRequest: dnrApi,
            webRequest: webRequestApi,
            webNavigation: webNavigationApi,
            cookies: cookiesApi,
            alarms: alarmsApi,
            notifications: notificationsApi,
            permissions: permissionsApi,
            management: managementApi,
            browsingData: browsingDataApi,
            privacy: privacyApi,
            extension: {
                getURL: runtimeApi.getURL,
                getBackgroundPage() { return null; },
                isAllowedIncognitoAccess(cb) { return resolveWithCallback(true, cb); },
                isAllowedFileSchemeAccess(cb) { return resolveWithCallback(false, cb); },
                inIncognitoContext: false
            }
        };

        if (contextType !== "content" && !window.__neoConsoleHooked) {
            window.__neoConsoleHooked = true;
            ["log", "info", "debug", "warn", "error"].forEach((lvl) => {
                const orig = console[lvl] ? console[lvl].bind(console) : console.log.bind(console);
                console[lvl] = function () {
                    try {
                        const txt = Array.from(arguments).map((a) => {
                            if (typeof a === "object") {
                                try { return JSON.stringify(a); } catch (_) { return String(a); }
                            }
                            return String(a);
                        }).join(" ");
                        logToNative(lvl, txt);
                    } catch (_) {}
                    return orig.apply(console, arguments);
                };
            });
            window.addEventListener("error", (ev) => {
                logToNative("error", (ev.message || "Uncaught error") + " @ " + (ev.filename || "") + ":" + (ev.lineno || 0));
            });
            window.addEventListener("unhandledrejection", (ev) => {
                logToNative("error", "UnhandledRejection: " + String(ev.reason && ev.reason.stack ? ev.reason.stack : ev.reason));
            });
        }

        if (contextType === "content") contentApis.set(contentKey, api);
        return api;
    }

    window.__neoCreateWebExtApi = createWebExtApi;
    window.__neoExtCallback = function (extKey, reqId, resultJson, errorMsg) {
        const d = window.__neoExtDispatchers && window.__neoExtDispatchers[extKey];
        if (!d) return;
        let parsed = null;
        if (resultJson !== null && resultJson !== undefined && resultJson !== "null") {
            try { parsed = JSON.parse(resultJson); } catch (_) { parsed = resultJson; }
        }
        d.onCallback(reqId, parsed, errorMsg);
    };
    window.__neoExtEmit = function (extKey, eventName, dataJson) {
        const d = window.__neoExtDispatchers && window.__neoExtDispatchers[extKey];
        if (!d) return;
        let parsed = {};
        if (dataJson) {
            try { parsed = JSON.parse(dataJson); } catch (_) {}
        }
        d.onEvent(eventName, parsed);
    };
})();
