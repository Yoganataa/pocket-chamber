(function () {
  'use strict';
  var host = window.localHostBridge;
  if (!host || typeof host.postMessage !== 'function') return;
  if (window.__localHostInstalled) return;
  try {
    Object.defineProperty(window, '__localHostInstalled', {
      value: true,
      configurable: false,
      writable: false,
    });
  } catch (error) {
    window.__localHostInstalled = true;
  }

  var PRESERVE_DESKTOP_SURFACE = __PRESERVE_DESKTOP_SURFACE__;

  function preserveDesktopSurfaceUrl(url) {
    if (!PRESERVE_DESKTOP_SURFACE || url === undefined || url === null) return url;
    try {
      var target = new URL(String(url), window.location.href);
      if (target.origin !== window.location.origin) return url;
      if (target.searchParams.get('surface') !== 'desktop') {
        target.searchParams.set('surface', 'desktop');
      }
      return target.href;
    } catch (error) {
      return url;
    }
  }

  function reportWindowLocation() {
    call('window.setLocation', { url: window.location.href }).catch(function () {});
  }

  function wrapHistoryMethod(nativeMethod, preserveSurface) {
    return function (state, title, url) {
      var result;
      if (arguments.length >= 3) {
        var nextUrl = preserveSurface ? preserveDesktopSurfaceUrl(url) : url;
        result = nativeMethod.call(this, state, title, nextUrl);
      } else {
        result = nativeMethod.apply(this, arguments);
      }
      reportWindowLocation();
      return result;
    };
  }

  if (typeof history !== 'undefined') {
    var nativePushState = history.pushState;
    var nativeReplaceState = history.replaceState;
    if (typeof nativePushState === 'function') {
      try {
        history.pushState = wrapHistoryMethod(nativePushState, PRESERVE_DESKTOP_SURFACE);
      } catch (error) {
        // Keep the native history method when it cannot be replaced.
      }
    }
    if (typeof nativeReplaceState === 'function') {
      try {
        history.replaceState = wrapHistoryMethod(nativeReplaceState, PRESERVE_DESKTOP_SURFACE);
      } catch (error) {
        // Keep the native history method when it cannot be replaced.
      }
    }
  }

  var NOTIFICATION_PERMISSION_KEY = 'local-host.notification-permission';
  function readStoredPermission() {
    try {
      var value = window.localStorage.getItem(NOTIFICATION_PERMISSION_KEY);
      return value === 'granted' || value === 'denied' ? value : '';
    } catch (error) {
      return '';
    }
  }
  function storePermission(value) {
    try {
      window.localStorage.setItem(NOTIFICATION_PERMISSION_KEY, value);
    } catch (error) {
      // Storage can be unavailable in private contexts; the host event still updates this page.
    }
  }
  var initialPermission = __INITIAL_NOTIFICATION_PERMISSION__;
  var notificationPermission = readStoredPermission();
  if (!notificationPermission) {
    notificationPermission = initialPermission === 'granted' || initialPermission === 'denied'
      ? initialPermission
      : 'default';
  }
  var requestSequence = 0;
  var pendingRequests = new Map();
  var notifications = new Map();
  var CHUNK_BYTES = 256 * 1024;
  var WINDOW_ID = __WINDOW_ID__;
  var WINDOW_NAME = __WINDOW_NAME__;
  var INITIAL_OPENER = __WINDOW_OPENER__;
  var INITIAL_WINDOWS = __INITIAL_WINDOWS__;
  var windowsById = new Map();
  var namedWindows = new Map();
  var openerProxy = null;

  var originalRevokeObjectURL = typeof URL.revokeObjectURL === 'function' ? URL.revokeObjectURL : null;
  var pinnedBlobUrls = new Map();
  var delayedBlobRevokes = new Set();

  function blobUrlKey(value) {
    try {
      return new URL(String(value), window.location.href).href;
    } catch (error) {
      return String(value);
    }
  }

  if (originalRevokeObjectURL) {
    try {
      URL.revokeObjectURL = function (value) {
        var key = blobUrlKey(value);
        if (pinnedBlobUrls.has(key)) {
          delayedBlobRevokes.add(key);
          return;
        }
        return originalRevokeObjectURL.call(URL, value);
      };
    } catch (error) {
      originalRevokeObjectURL = null;
    }
  }

  function pinBlobUrl(key) {
    pinnedBlobUrls.set(key, (pinnedBlobUrls.get(key) || 0) + 1);
  }

  function releaseBlobUrl(key) {
    var remaining = (pinnedBlobUrls.get(key) || 1) - 1;
    if (remaining > 0) {
      pinnedBlobUrls.set(key, remaining);
      return;
    }
    pinnedBlobUrls.delete(key);
    if (delayedBlobRevokes.has(key)) {
      delayedBlobRevokes.delete(key);
      if (originalRevokeObjectURL) {
        try {
          originalRevokeObjectURL.call(URL, key);
        } catch (error) {
          // The page already revoked this URL.
        }
      }
    }
  }

  function createLocationProxy(proxy) {
    return {
      get href() { return proxy.__href; },
      set href(value) { navigateWindowProxy(proxy, value); },
      assign: function (value) { navigateWindowProxy(proxy, value); },
      replace: function (value) { navigateWindowProxy(proxy, value); },
      toString: function () { return proxy.__href; },
      valueOf: function () { return proxy.__href; },
    };
  }

  function LocalWindowProxy(id, name, href, closed) {
    this.__id = id;
    this.__name = name || '';
    this.__href = href || '';
    this.__closed = Boolean(closed);
    this.__location = null;
  }

  Object.defineProperties(LocalWindowProxy.prototype, {
    closed: {
      enumerable: true,
      get: function () { return this.__closed; },
    },
    location: {
      enumerable: true,
      get: function () {
        if (!this.__location) this.__location = createLocationProxy(this);
        return this.__location;
      },
    },
  });

  LocalWindowProxy.prototype.focus = function () {
    if (this.__closed) return;
    call('window.focus', { targetId: this.__id }).catch(function () {});
  };

  LocalWindowProxy.prototype.close = function () {
    if (this.__closed) return;
    var proxy = this;
    call('window.close', { targetId: this.__id }).then(function () {
      markProxyClosed(proxy.__id);
    }, function () {});
  };

  function removeProxyFromNames(proxy) {
    var name = proxy.__name;
    if (name && namedWindows.get(name) === proxy) namedWindows.delete(name);
  }

  function markProxyClosed(id) {
    var proxy = windowsById.get(id);
    if (!proxy) return null;
    proxy.__closed = true;
    removeProxyFromNames(proxy);
    windowsById.delete(id);
    return proxy;
  }

  function upsertProxy(id, name, href, closed) {
    if (!id) return null;
    var proxy = windowsById.get(id);
    if (!proxy) {
      proxy = new LocalWindowProxy(id, name, href, closed);
      windowsById.set(id, proxy);
    } else {
      if (typeof name === 'string' && name) {
        removeProxyFromNames(proxy);
        proxy.__name = name;
      }
      if (typeof href === 'string') proxy.__href = href;
      if (typeof closed === 'boolean') proxy.__closed = closed;
    }
    if (proxy.__closed) {
      removeProxyFromNames(proxy);
      windowsById.delete(id);
    } else if (proxy.__name && proxy.__name !== '_blank') {
      namedWindows.set(proxy.__name, proxy);
    }
    return proxy;
  }

  function applyWindowOpenResult(result, fallbackProxy) {
    if (!result || typeof result.windowId !== 'string') {
      if (fallbackProxy) markProxyClosed(fallbackProxy.__id);
      return null;
    }
    if (fallbackProxy && result.windowId !== fallbackProxy.__id) {
      markProxyClosed(fallbackProxy.__id);
    }
    return upsertProxy(result.windowId, result.name, result.href, Boolean(result.closed));
  }

  function navigateWindowProxy(proxy, value) {
    if (!proxy || proxy.__closed) return;
    var resolved;
    try {
      resolved = new URL(String(value), window.location.href);
    } catch (error) {
      return;
    }
    if (resolved.origin !== window.location.origin) return;
    proxy.__href = resolved.href;
    call('window.open', {
      windowId: proxy.__id,
      name: proxy.__name,
      url: resolved.href,
      existingId: proxy.__id,
    }).then(function (result) {
      applyWindowOpenResult(result, proxy);
    }, function () {});
  }

  function openExternalWindow(href) {
    call('window.openExternal', { url: href }).catch(function () {});
    return null;
  }

  function localWindowOpen(url, target, features) {
    var rawUrl = arguments.length > 0 && url !== undefined && url !== null ? String(url) : '';
    var rawTarget = arguments.length > 1 && target !== undefined && target !== null ? String(target) : '_blank';
    var targetName = rawTarget.trim() || '_blank';
    var resolved = null;
    var hasUrl = rawUrl.length > 0;
    if (hasUrl) {
      try {
        resolved = new URL(rawUrl, window.location.href);
      } catch (error) {
        return null;
      }
      if (resolved.protocol === 'http:' || resolved.protocol === 'https:') {
        if (resolved.origin !== window.location.origin) {
          return openExternalWindow(resolved.href);
        }
      } else if (resolved.protocol === 'mailto:' || resolved.protocol === 'tel:') {
        return openExternalWindow(resolved.href);
      } else if (resolved.protocol === 'about:') {
        if (resolved.href !== 'about:blank') return null;
      } else {
        return null;
      }
    }
    if (targetName === '_self' || targetName === '_parent' || targetName === '_top') {
      if (hasUrl && resolved && resolved.origin === window.location.origin) {
        window.location.assign(resolved.href);
      }
      return window;
    }
    var lookupName = targetName === '_blank' ? '' : targetName;
    var existing = lookupName ? namedWindows.get(lookupName) : null;
    if (existing && existing.__closed) {
      markProxyClosed(existing.__id);
      existing = null;
    }
    if (existing) {
      var requestedUrl = hasUrl ? resolved.href : '';
      if (requestedUrl) existing.__href = requestedUrl;
      call('window.open', {
        windowId: existing.__id,
        name: lookupName || existing.__name || '',
        url: requestedUrl,
        existingId: existing.__id,
      }).then(function (result) {
        applyWindowOpenResult(result, existing);
      }, function (error) {
        if (error && error.name === 'InvalidStateError') markProxyClosed(existing.__id);
      });
      return existing;
    }
    var id = 'w-' + Date.now().toString(36) + '-' + Math.random().toString(36).slice(2, 10);
    var initialHref = hasUrl ? resolved.href : 'about:blank';
    var proxy = upsertProxy(id, lookupName || '_blank', initialHref, false);
    call('window.open', {
      windowId: id,
      name: lookupName || '_blank',
      url: initialHref,
    }).then(function (result) {
      applyWindowOpenResult(result, proxy);
    }, function () {
      markProxyClosed(id);
    });
    return proxy;
  }

  function initializeWindowProxies() {
    if (Array.isArray(INITIAL_WINDOWS)) {
      for (var index = 0; index < INITIAL_WINDOWS.length; index++) {
        var item = INITIAL_WINDOWS[index];
        if (item && typeof item.id === 'string') {
          upsertProxy(item.id, item.name, item.href, false);
        }
      }
    }
    if (INITIAL_OPENER && typeof INITIAL_OPENER.id === 'string') {
      openerProxy = upsertProxy(INITIAL_OPENER.id, INITIAL_OPENER.name, INITIAL_OPENER.href, false);
    }
  }

  initializeWindowProxies();

  try {
    window.open = localWindowOpen;
  } catch (error) {
    // The host bridge cannot replace window.open in this WebView.
  }

  try {
    Object.defineProperty(window, 'opener', {
      configurable: true,
      enumerable: true,
      get: function () { return openerProxy; },
    });
  } catch (error) {
    try {
      window.opener = openerProxy;
    } catch (innerError) {
      // Ignore an immutable opener property.
    }
  }

  try {
    Object.defineProperty(window, 'name', {
      configurable: true,
      get: function () { return WINDOW_NAME; },
      set: function (value) { WINDOW_NAME = String(value); },
    });
  } catch (error) {
    if (WINDOW_NAME) {
      try {
        window.name = WINDOW_NAME;
      } catch (innerError) {
        // Ignore an immutable name property.
      }
    }
  }

  if (WINDOW_ID !== 'main') {
    try {
      window.close = function () {
        call('window.close', { targetId: WINDOW_ID }).catch(function () {});
      };
    } catch (error) {
      // Ignore when close cannot be replaced.
    }
  }

  try {
    window.focus = function () {
      call('window.focus', { targetId: WINDOW_ID }).catch(function () {});
    };
  } catch (error) {
    // Ignore when focus cannot be replaced.
  }

  function post(message) {
    host.postMessage(JSON.stringify(message));
  }

  function createDomError(name, message) {
    try {
      if (typeof DOMException === 'function') return new DOMException(message, name);
    } catch (error) {
      // Fall through to an Error with the same name.
    }
    var fallback = new Error(message);
    fallback.name = name;
    return fallback;
  }

  function call(method, params) {
    return new Promise(function (resolve, reject) {
      var id = 'r' + (++requestSequence);
      pendingRequests.set(id, { resolve: resolve, reject: reject });
      try {
        post({ id: id, method: method, params: params || {} });
      } catch (error) {
        pendingRequests.delete(id);
        reject(error);
      }
    });
  }

  window.__localHostReceive = function (payload) {
    var message;
    try {
      message = typeof payload === 'string' ? JSON.parse(payload) : payload;
    } catch (error) {
      return;
    }
    if (!message || typeof message !== 'object') return;

    if (message.kind === 'response') {
      var pending = pendingRequests.get(message.id);
      if (!pending) return;
      pendingRequests.delete(message.id);
      if (message.ok) {
        pending.resolve(message.result);
      } else {
        var failure = message.error || {};
        pending.reject(createDomError(failure.name || 'Error', failure.message || 'Host request failed'));
      }
      return;
    }

    if (message.kind === 'event') {
      var data = message.payload || {};
      if (
        message.event === 'window.opened' ||
        message.event === 'window.location' ||
        message.event === 'window.closed'
      ) {
        if (data && typeof data.windowId === 'string' && data.windowId !== WINDOW_ID) {
          upsertProxy(data.windowId, data.name, data.href, data.closed === true);
        }
        return;
      }
      if (message.event === 'notification.permission') {
        notificationPermission = data.permission === 'granted' || data.permission === 'denied'
          ? data.permission
          : 'default';
        storePermission(notificationPermission);
        return;
      }
      if (message.event === 'notification.click') {
        var notification = notifications.get(data.id);
        if (notification) {
          notification.__handleClick();
          return;
        }
        if (typeof data.url === 'string' && data.url) {
          navigateToNotificationTarget(data.url);
        }
      }
    }
  };

  try {
    var nativeHasFocus = Document.prototype.hasFocus;
    if (typeof nativeHasFocus === 'function') {
      Object.defineProperty(Document.prototype, 'hasFocus', {
        configurable: true,
        writable: true,
        value: function () {
          if (this.visibilityState === 'hidden') return false;
          return nativeHasFocus.apply(this, arguments);
        },
      });
    }
  } catch (error) {
    // Keep the WebView implementation when the prototype cannot be updated.
  }

  function notificationTargetUrl(data) {
    try {
      if (!data || typeof data !== 'object') return '';
      if (typeof data.url === 'string' && data.url.trim()) return data.url.trim();
      if (typeof data.sessionId === 'string' && data.sessionId.trim()) {
        return '/?session=' + encodeURIComponent(data.sessionId.trim());
      }
    } catch (error) {
      // Ignore malformed notification data.
    }
    return '';
  }

  function navigateToNotificationTarget(rawUrl) {
    if (typeof rawUrl !== 'string' || !rawUrl) return false;
    try {
      var target = new URL(rawUrl, window.location.origin);
      if (target.origin !== window.location.origin) return false;
      window.location.assign(target.href);
      return true;
    } catch (error) {
      return false;
    }
  }

  function LocalNotification(title, options) {
    if (!(this instanceof LocalNotification)) {
      throw new TypeError("Failed to construct 'Notification': Please use the 'new' operator.");
    }
    if (arguments.length < 1) {
      throw new TypeError("Failed to construct 'Notification': 1 argument is required.");
    }
    options = options && typeof options === 'object' ? options : {};
    this.title = String(title);
    this.body = options.body === undefined || options.body === null ? '' : String(options.body);
    this.icon = options.icon ? String(options.icon) : '';
    this.badge = options.badge ? String(options.badge) : '';
    this.tag = options.tag === undefined || options.tag === null ? '' : String(options.tag);
    this.data = options.data === undefined ? null : options.data;
    this.dir = options.dir || 'auto';
    this.lang = options.lang || '';
    this.silent = Boolean(options.silent);
    this.requireInteraction = Boolean(options.requireInteraction);
    this.timestamp = typeof options.timestamp === 'number' ? options.timestamp : Date.now();
    this.onclick = null;
    this.onshow = null;
    this.onerror = null;
    this.onclose = null;
    this.__listeners = new Map();
    this.__id = 'notification-' + (++requestSequence) + '-' + Date.now().toString(36);
    this.__closed = false;
    this.__targetUrl = notificationTargetUrl(this.data);

    notifications.set(this.__id, this);
    var self = this;
    setTimeout(function () {
      if (!self.__closed) self.__dispatch('show', {});
    }, 0);
    this.__showPromise = call('notification.show', {
      id: this.__id,
      title: this.title,
      body: this.body,
      tag: this.tag,
      silent: this.silent,
      dataUrl: this.__targetUrl,
    });
    this.__showPromise.catch(function (error) {
      self.__dispatch('error', {
        error: error && error.name ? error.name : 'Error',
        message: error && error.message ? error.message : '',
      });
      notifications.delete(self.__id);
    });
  }

  LocalNotification.prototype.addEventListener = function (type, listener) {
    if (typeof listener !== 'function' && (!listener || typeof listener.handleEvent !== 'function')) return;
    var list = this.__listeners.get(type);
    if (!list) {
      list = [];
      this.__listeners.set(type, list);
    }
    if (list.indexOf(listener) === -1) list.push(listener);
  };

  LocalNotification.prototype.removeEventListener = function (type, listener) {
    var list = this.__listeners.get(type);
    if (!list) return;
    var index = list.indexOf(listener);
    if (index !== -1) list.splice(index, 1);
  };

  LocalNotification.prototype.dispatchEvent = function (event) {
    if (!event || typeof event.type !== 'string') return true;
    return this.__invoke(event);
  };

  LocalNotification.prototype.__dispatch = function (type, properties) {
    var event = {
      type: type,
      target: this,
      currentTarget: this,
      timeStamp: Date.now(),
      defaultPrevented: false,
      preventDefault: function () {
        this.defaultPrevented = true;
      },
      stopPropagation: function () {},
      stopImmediatePropagation: function () {},
    };
    if (properties) {
      for (var key in properties) {
        if (Object.prototype.hasOwnProperty.call(properties, key)) event[key] = properties[key];
      }
    }
    return this.__invoke(event);
  };

  LocalNotification.prototype.__invoke = function (event) {
    var stopped = false;
    event.stopImmediatePropagation = function () {
      stopped = true;
    };
    var invoke = function (listener) {
      if (stopped) return;
      try {
        if (typeof listener === 'function') {
          listener.call(this, event);
        } else if (listener && typeof listener.handleEvent === 'function') {
          listener.handleEvent(event);
        }
      } catch (error) {
        console.error('[local-host] Notification listener failed', error);
      }
    };
    var handler = this['on' + event.type];
    if (typeof handler === 'function') invoke.call(this, handler);
    var list = this.__listeners.get(event.type);
    if (list) {
      list.slice().forEach(function (listener) {
        invoke.call(this, listener);
      }, this);
    }
    return !event.defaultPrevented;
  };

  LocalNotification.prototype.__handleClick = function () {
    if (this.__closed) return;
    var notPrevented = this.__dispatch('click', {});
    if (notPrevented && this.__targetUrl) {
      navigateToNotificationTarget(this.__targetUrl);
    }
    if (!this.__closed) this.close();
  };

  LocalNotification.prototype.close = function () {
    if (this.__closed) return;
    this.__closed = true;
    notifications.delete(this.__id);
    call('notification.close', { id: this.__id }).catch(function () {});
    this.__dispatch('close', {});
  };

  Object.defineProperty(LocalNotification, 'permission', {
    configurable: true,
    enumerable: true,
    get: function () {
      return notificationPermission;
    },
  });
  Object.defineProperty(LocalNotification, 'maxActions', {
    configurable: true,
    value: 2,
  });
  LocalNotification.requestPermission = function (callback) {
    var promise = call('notification.requestPermission', {}).then(function (permission) {
      notificationPermission = permission === 'granted' || permission === 'denied' ? permission : 'default';
      storePermission(notificationPermission);
      return notificationPermission;
    }, function () {
      notificationPermission = 'denied';
      storePermission(notificationPermission);
      return 'denied';
    });
    if (typeof callback === 'function') {
      promise.then(function (permission) {
        callback(permission);
      }, function () {
        callback('denied');
      });
    }
    return promise;
  };

  try {
    Object.defineProperty(window, 'Notification', {
      configurable: true,
      writable: true,
      enumerable: true,
      value: LocalNotification,
    });
  } catch (error) {
    window.Notification = LocalNotification;
  }

  function replaceClipboardMethod(name, replacement) {
    var clipboard = navigator.clipboard;
    if (!clipboard) return false;
    try {
      Object.defineProperty(clipboard, name, {
        configurable: true,
        writable: true,
        value: replacement,
      });
      return true;
    } catch (error) {
      try {
        if (typeof Clipboard !== 'undefined' && Clipboard.prototype) {
          Object.defineProperty(Clipboard.prototype, name, {
            configurable: true,
            writable: true,
            value: replacement,
          });
          return true;
        }
      } catch (innerError) {
        // Ignore unavailable clipboard prototypes.
      }
    }
    return false;
  }

  function installClipboardBridge() {
    if (!navigator.clipboard) return;
    replaceClipboardMethod('readText', function () {
      return call('clipboard.readText', {}).then(function (text) {
        return typeof text === 'string' ? text : '';
      });
    });
    replaceClipboardMethod('writeText', function (text) {
      return call('clipboard.writeText', { text: String(text) }).then(function () {});
    });
  }
  installClipboardBridge();
  if (!navigator.clipboard) {
    document.addEventListener('DOMContentLoaded', installClipboardBridge, { once: true });
  }

  function bytesToBase64(bytes) {
    var binary = '';
    for (var offset = 0; offset < bytes.length; offset += 0x8000) {
      var slice = bytes.subarray(offset, offset + 0x8000);
      binary += String.fromCharCode.apply(null, slice);
    }
    return btoa(binary);
  }

  function safeDecode(value) {
    try {
      return decodeURIComponent(value);
    } catch (error) {
      return value;
    }
  }

  function fileNameFromUrl(href) {
    try {
      var parsed = new URL(href, window.location.href);
      if (parsed.protocol === 'blob:') {
        var inner = new URL(parsed.pathname);
        var innerName = inner.pathname.split('/').filter(Boolean).pop();
        if (innerName) return safeDecode(innerName);
      }
      if (parsed.protocol === 'data:') return '';
      var segment = parsed.pathname.split('/').filter(Boolean).pop();
      return segment ? safeDecode(segment) : '';
    } catch (error) {
      return '';
    }
  }

  function fileNameFromDisposition(header) {
    if (!header) return '';
    var encoded = /filename\*\s*=\s*(?:UTF-8'')?([^;]+)/i.exec(header);
    if (encoded && encoded[1]) {
      return safeDecode(encoded[1].trim().replace(/^"|"$/g, ''));
    }
    var plain = /filename\s*=\s*"([^"]+)"|filename\s*=\s*([^;]+)/i.exec(header);
    var value = plain ? (plain[1] || plain[2] || '') : '';
    return value.trim().replace(/^"|"$/g, '');
  }

  async function uploadBlob(blob, name, purpose) {
    var transferId = 'transfer-' + (++requestSequence) + '-' + Date.now().toString(36);
    await call('file.begin', {
      transferId: transferId,
      purpose: purpose,
      name: name || 'download',
      mime: blob.type || 'application/octet-stream',
      size: blob.size,
    });
    try {
      for (var offset = 0; offset < blob.size; offset += CHUNK_BYTES) {
        var bytes = new Uint8Array(await blob.slice(offset, offset + CHUNK_BYTES).arrayBuffer());
        await call('file.chunk', {
          transferId: transferId,
          data: bytesToBase64(bytes),
        });
      }
      await call('file.end', { transferId: transferId });
      return transferId;
    } catch (error) {
      call('file.abort', { transferId: transferId }).catch(function () {});
      throw error;
    }
  }

  async function saveUrlToDevice(url, suggestedName) {
    var parsed = new URL(url, window.location.href);
    if (
      parsed.protocol !== 'http:' &&
      parsed.protocol !== 'https:' &&
      parsed.protocol !== 'blob:' &&
      parsed.protocol !== 'data:'
    ) {
      throw new TypeError('Unsupported download URL');
    }
    var pinnedBlob = parsed.protocol === 'blob:' ? parsed.href : '';
    if (pinnedBlob) pinBlobUrl(pinnedBlob);
    try {
      var response = await fetch(parsed.href, {
        credentials: 'same-origin',
        cache: 'no-store',
      });
      if (!response.ok) throw new Error('Download failed (' + response.status + ')');
      var blob = await response.blob();
      var name = suggestedName ||
        fileNameFromDisposition(response.headers.get('content-disposition')) ||
        fileNameFromUrl(parsed.href) ||
        'download';
      await uploadBlob(blob, name, 'download');
    } finally {
      if (pinnedBlob) releaseBlobUrl(pinnedBlob);
    }
  }

  function reportDownloadFailure(error) {
    console.warn('[local-host] Download failed', error);
    call('ui.toast', { code: 'downloadFailed' }).catch(function () {});
  }

  window.__localHostDownloadUrl = function (url, name) {
    return saveUrlToDevice(url, name || '').catch(reportDownloadFailure);
  };

  function findAnchor(event) {
    var path = typeof event.composedPath === 'function' ? event.composedPath() : [];
    for (var index = 0; index < path.length; index++) {
      var node = path[index];
      if (node && node.tagName === 'A' && typeof node.getAttribute === 'function') return node;
    }
    var target = event.target;
    while (target && target !== document) {
      if (target.tagName === 'A' && typeof target.getAttribute === 'function') return target;
      target = target.parentNode;
    }
    return null;
  }

  document.addEventListener('click', function (event) {
    if (!event || event.defaultPrevented) return;
    var anchor = findAnchor(event);
    if (!anchor) return;
    var downloadAttribute = anchor.getAttribute('download');
    if (downloadAttribute === null) return;
    var rawHref = anchor.href || anchor.getAttribute('href');
    if (!rawHref) return;
    var url;
    try {
      url = new URL(rawHref, document.baseURI || window.location.href);
    } catch (error) {
      return;
    }
    var isLocalHttp = (url.protocol === 'http:' || url.protocol === 'https:') && url.origin === window.location.origin;
    if (url.protocol !== 'blob:' && url.protocol !== 'data:' && !isLocalHttp) return;

    event.preventDefault();
    event.stopPropagation();
    if (typeof event.stopImmediatePropagation === 'function') event.stopImmediatePropagation();
    saveUrlToDevice(url.href, downloadAttribute || '').catch(reportDownloadFailure);
  }, true);

  function isShareableFiles(files) {
    if (!Array.isArray(files) || files.length === 0) return false;
    for (var index = 0; index < files.length; index++) {
      if (!(files[index] instanceof Blob)) return false;
    }
    return true;
  }

  function canShareData(data) {
    if (!data || typeof data !== 'object') return false;
    if (data.files !== undefined) return isShareableFiles(data.files);
    var hasText = typeof data.text === 'string' && data.text.length > 0;
    var hasUrl = typeof data.url === 'string' && data.url.length > 0;
    return hasText || hasUrl;
  }

  function defineNavigatorMethod(name, value) {
    try {
      Object.defineProperty(Navigator.prototype, name, {
        configurable: true,
        writable: true,
        value: value,
      });
      return;
    } catch (error) {
      // Fall back to a method on the navigator instance.
    }
    try {
      Object.defineProperty(navigator, name, {
        configurable: true,
        writable: true,
        value: value,
      });
    } catch (error) {
      // Ignore when the method cannot be installed.
    }
  }

  defineNavigatorMethod('canShare', function (data) {
    return canShareData(data);
  });

  defineNavigatorMethod('share', function (data) {
    if (!canShareData(data)) {
      return Promise.reject(new TypeError('Invalid share data'));
    }
    var files = [];
    if (Array.isArray(data.files)) {
      for (var index = 0; index < data.files.length; index++) {
        var file = data.files[index];
        var name = file && typeof file.name === 'string' && file.name ? file.name : ('file-' + (index + 1));
        files.push({ file: file, name: name });
      }
    }
    return (async function () {
      var ids = [];
      try {
        for (var fileIndex = 0; fileIndex < files.length; fileIndex++) {
          var id = await uploadBlob(files[fileIndex].file, files[fileIndex].name, 'share');
          ids.push(id);
        }
        await call('share.open', {
          ids: ids,
          title: typeof data.title === 'string' ? data.title : '',
          text: typeof data.text === 'string' ? data.text : '',
          url: typeof data.url === 'string' ? data.url : '',
        });
      } catch (error) {
        ids.forEach(function (id) {
          call('file.abort', { transferId: id }).catch(function () {});
        });
        throw error;
      }
    })();
  });

  function bytesToBase64Url(bytes) {
    var binary = '';
    for (var offset = 0; offset < bytes.length; offset += 0x8000) {
      var slice = bytes.subarray(offset, offset + 0x8000);
      binary += String.fromCharCode.apply(null, slice);
    }
    return btoa(binary).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
  }

  function base64UrlToBytes(value) {
    var normalized = String(value || '').replace(/-/g, '+').replace(/_/g, '/');
    while (normalized.length % 4) normalized += '=';
    var binary = atob(normalized);
    var bytes = new Uint8Array(binary.length);
    for (var index = 0; index < binary.length; index++) {
      bytes[index] = binary.charCodeAt(index);
    }
    return bytes;
  }

  function normalizeApplicationServerKey(value) {
    if (value === undefined || value === null) return '';
    if (typeof value === 'string') return value.trim();
    if (typeof ArrayBuffer !== 'undefined' && value instanceof ArrayBuffer) {
      return bytesToBase64Url(new Uint8Array(value));
    }
    if (typeof ArrayBuffer !== 'undefined' && ArrayBuffer.isView && ArrayBuffer.isView(value)) {
      return bytesToBase64Url(new Uint8Array(value.buffer, value.byteOffset, value.byteLength));
    }
    if (typeof value === 'object' && typeof value.length === 'number') {
      return bytesToBase64Url(Uint8Array.from(value));
    }
    throw new TypeError('applicationServerKey must be an ArrayBuffer, ArrayBufferView, or base64url string.');
  }

  function applicationServerKeyBytes(value) {
    if (value === undefined || value === null) return null;
    if (typeof ArrayBuffer !== 'undefined' && value instanceof ArrayBuffer) return value.slice(0);
    if (typeof ArrayBuffer !== 'undefined' && ArrayBuffer.isView && ArrayBuffer.isView(value)) {
      return value.buffer.slice(value.byteOffset, value.byteOffset + value.byteLength);
    }
    var bytes = base64UrlToBytes(normalizeApplicationServerKey(value));
    return bytes.buffer.slice(bytes.byteOffset, bytes.byteOffset + bytes.byteLength);
  }

  function LocalPushSubscription(data, applicationServerKey) {
    if (!data || typeof data.endpoint !== 'string' || !data.keys) {
      throw new TypeError('Invalid push subscription data.');
    }
    this.endpoint = data.endpoint;
    this.expirationTime = null;
    this.options = { userVisibleOnly: true };
    if (applicationServerKey) {
      this.options.applicationServerKey = applicationServerKey;
    }
    this.__keys = {
      p256dh: String(data.keys.p256dh || ''),
      auth: String(data.keys.auth || ''),
    };
  }

  LocalPushSubscription.prototype.toJSON = function () {
    return {
      endpoint: this.endpoint,
      expirationTime: this.expirationTime,
      keys: {
        p256dh: this.__keys.p256dh,
        auth: this.__keys.auth,
      },
    };
  };

  LocalPushSubscription.prototype.getKey = function (name) {
    var value = this.__keys[name];
    if (typeof value !== 'string' || !value) return null;
    var bytes = base64UrlToBytes(value);
    return bytes.buffer.slice(bytes.byteOffset, bytes.byteOffset + bytes.byteLength);
  };

  LocalPushSubscription.prototype.unsubscribe = function () {
    var self = this;
    return call('push.unsubscribe', { endpoint: self.endpoint }).then(function (removed) {
      if (pushSubscription === self) pushSubscription = null;
      return Boolean(removed);
    }, function (error) {
      if (pushSubscription === self) pushSubscription = null;
      throw error;
    });
  };

  var pushSubscription = null;

  function subscriptionFromData(data, applicationServerKey) {
    if (!data || typeof data !== 'object' || typeof data.endpoint !== 'string') {
      pushSubscription = null;
      return null;
    }
    if (
      pushSubscription &&
      pushSubscription.endpoint === data.endpoint &&
      pushSubscription.__keys.p256dh === String(data.keys && data.keys.p256dh || '') &&
      pushSubscription.__keys.auth === String(data.keys && data.keys.auth || '')
    ) {
      return pushSubscription;
    }
    pushSubscription = new LocalPushSubscription(data, applicationServerKey || null);
    return pushSubscription;
  }

  function getLocalPushSubscription() {
    return call('push.getSubscription', {}).then(function (result) {
      return subscriptionFromData(result, null);
    });
  }

  function subscribeLocalPush(options) {
    if (!options || typeof options !== 'object' || options.userVisibleOnly !== true) {
      return Promise.reject(new TypeError('PushManager.subscribe requires userVisibleOnly: true.'));
    }
    var keyValue = options.applicationServerKey;
    var keyString;
    var keyBytes = null;
    try {
      keyString = normalizeApplicationServerKey(keyValue);
      keyBytes = applicationServerKeyBytes(keyValue);
    } catch (error) {
      return Promise.reject(error);
    }
    return call('push.subscribe', { applicationServerKey: keyString }).then(function (result) {
      var subscription = subscriptionFromData(result, keyBytes);
      if (!subscription) throw new Error('Local push subscription response is invalid.');
      return subscription;
    });
  }

  function pushPermissionState() {
    if (notificationPermission === 'granted') return Promise.resolve('granted');
    if (notificationPermission === 'denied') return Promise.resolve('denied');
    return Promise.resolve('prompt');
  }

  function LocalPushManager(registration) {
    this.__registration = registration || null;
  }

  LocalPushManager.prototype.getSubscription = function () {
    return getLocalPushSubscription();
  };

  LocalPushManager.prototype.subscribe = function (options) {
    return subscribeLocalPush(options);
  };

  LocalPushManager.prototype.permissionState = function () {
    return pushPermissionState();
  };

  try {
    Object.defineProperty(window, 'PushManager', {
      configurable: true,
      writable: true,
      enumerable: false,
      value: LocalPushManager,
    });
  } catch (error) {
    try {
      window.PushManager = LocalPushManager;
    } catch (innerError) {
      // Ignore when the global cannot be replaced.
    }
  }
  try {
    Object.defineProperty(window, 'PushSubscription', {
      configurable: true,
      writable: true,
      enumerable: false,
      value: LocalPushSubscription,
    });
  } catch (error) {
    try {
      window.PushSubscription = LocalPushSubscription;
    } catch (innerError) {
      // Ignore when the global cannot be replaced.
    }
  }

  var serviceWorkerRegistration = null;

  function createServiceWorkerRegistration(scriptUrl, scopeUrl) {
    var listeners = new Map();
    var resolvedScript = new URL(scriptUrl || '/sw.js', window.location.origin).href;
    var resolvedScope = new URL(scopeUrl || '/', window.location.origin).href;
    var worker = {
      state: 'activated',
      scriptURL: resolvedScript,
      scope: resolvedScope,
      onstatechange: null,
      __listeners: new Map(),
      addEventListener: function (type, listener) {
        if (typeof listener !== 'function' && (!listener || typeof listener.handleEvent !== 'function')) return;
        var list = this.__listeners.get(type);
        if (!list) {
          list = [];
          this.__listeners.set(type, list);
        }
        if (list.indexOf(listener) === -1) list.push(listener);
      },
      removeEventListener: function (type, listener) {
        var list = this.__listeners.get(type);
        if (!list) return;
        var index = list.indexOf(listener);
        if (index !== -1) list.splice(index, 1);
      },
      postMessage: function () {},
    };
    var registration = {
      installing: null,
      waiting: null,
      active: worker,
      scope: resolvedScope,
      updateViaCache: 'imports',
      __unregistered: false,
      __listeners: listeners,
      addEventListener: function (type, listener) {
        if (typeof listener !== 'function' && (!listener || typeof listener.handleEvent !== 'function')) return;
        var list = listeners.get(type);
        if (!list) {
          list = [];
          listeners.set(type, list);
        }
        if (list.indexOf(listener) === -1) list.push(listener);
      },
      removeEventListener: function (type, listener) {
        var list = listeners.get(type);
        if (!list) return;
        var index = list.indexOf(listener);
        if (index !== -1) list.splice(index, 1);
      },
      update: function () {
        return Promise.resolve(registration);
      },
      unregister: function () {
        registration.__unregistered = true;
        if (serviceWorkerRegistration === registration) serviceWorkerRegistration = null;
        return Promise.resolve(true);
      },
      showNotification: function (title, options) {
        var notification;
        try {
          notification = new LocalNotification(title, options);
        } catch (error) {
          return Promise.reject(error);
        }
        return notification.__showPromise.then(function () {
          return undefined;
        });
      },
      getNotifications: function (filter) {
        var tagFilter = filter && typeof filter === 'object' && typeof filter.tag === 'string'
          ? filter.tag
          : null;
        var result = [];
        notifications.forEach(function (notification) {
          if (!notification || notification.__closed) return;
          if (tagFilter !== null && notification.tag !== tagFilter) return;
          result.push(notification);
        });
        return Promise.resolve(result);
      },
    };
    registration.pushManager = new LocalPushManager(registration);
    return registration;
  }

  function getOrCreateServiceWorkerRegistration() {
    if (!serviceWorkerRegistration || serviceWorkerRegistration.__unregistered) {
      serviceWorkerRegistration = createServiceWorkerRegistration('/sw.js', '/');
    }
    return serviceWorkerRegistration;
  }

  var serviceWorkerContainer = {
    controller: null,
    oncontrollerchange: null,
    onmessage: null,
    onmessageerror: null,
    addEventListener: function () {},
    removeEventListener: function () {},
    startMessages: function () {},
    register: function (scriptURL, options) {
      try {
        var resolved = new URL(String(scriptURL || '/sw.js'), window.location.origin);
        if (resolved.origin !== window.location.origin) {
          return Promise.reject(createDomError('SecurityError', 'Service worker script must be same-origin.'));
        }
        var scope = options && typeof options === 'object' && options.scope
          ? new URL(String(options.scope), window.location.origin)
          : new URL('/', window.location.origin);
        if (scope.origin !== window.location.origin) {
          return Promise.reject(createDomError('SecurityError', 'Service worker scope must be same-origin.'));
        }
        if (!serviceWorkerRegistration || serviceWorkerRegistration.__unregistered) {
          serviceWorkerRegistration = createServiceWorkerRegistration(resolved.href, scope.href);
        } else {
          serviceWorkerRegistration.scope = scope.href;
          serviceWorkerRegistration.active.scriptURL = resolved.href;
          serviceWorkerRegistration.active.scope = scope.href;
        }
        return Promise.resolve(serviceWorkerRegistration);
      } catch (error) {
        return Promise.reject(error);
      }
    },
    getRegistration: function (clientURL) {
      if (!serviceWorkerRegistration || serviceWorkerRegistration.__unregistered) return Promise.resolve(undefined);
      if (clientURL) {
        try {
          var target = new URL(String(clientURL), window.location.href).href;
          if (target.indexOf(serviceWorkerRegistration.scope) !== 0) return Promise.resolve(undefined);
        } catch (error) {
          return Promise.resolve(undefined);
        }
      }
      return Promise.resolve(serviceWorkerRegistration);
    },
    getRegistrations: function () {
      if (!serviceWorkerRegistration || serviceWorkerRegistration.__unregistered) return Promise.resolve([]);
      return Promise.resolve([serviceWorkerRegistration]);
    },
  };
  try {
    Object.defineProperty(serviceWorkerContainer, 'ready', {
      configurable: true,
      enumerable: true,
      get: function () {
        return Promise.resolve(getOrCreateServiceWorkerRegistration());
      },
    });
  } catch (error) {
    serviceWorkerContainer.ready = Promise.resolve(getOrCreateServiceWorkerRegistration());
  }

  function installServiceWorkerShim() {
    var descriptor = {
      configurable: true,
      enumerable: true,
      get: function () {
        return serviceWorkerContainer;
      },
    };
    try {
      Object.defineProperty(Navigator.prototype, 'serviceWorker', descriptor);
      return;
    } catch (error) {
      // Fall back to an own property on the navigator instance.
    }
    try {
      Object.defineProperty(navigator, 'serviceWorker', descriptor);
      return;
    } catch (error) {
      // Fall back to direct assignment where properties are writable.
    }
    try {
      navigator.serviceWorker = serviceWorkerContainer;
    } catch (error) {
      // The host cannot expose the service worker shim in this WebView.
    }
  }
  installServiceWorkerShim();

  function announceReady() {
    try {
      post({ method: 'bridge.ready' });
    } catch (error) {
      // The host will deliver late events on the next page load.
    }
  }

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', announceReady, { once: true });
  } else {
    announceReady();
  }
})();
