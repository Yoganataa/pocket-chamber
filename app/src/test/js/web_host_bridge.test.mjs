import assert from 'node:assert/strict';
import fs from 'node:fs';
import test from 'node:test';
import vm from 'node:vm';

const template = fs.readFileSync(
  new URL('../../main/res/raw/web_host_bridge.js', import.meta.url),
  'utf8',
);

function createPage(options = {}) {
  const {
    href = 'http://127.0.0.1:3100/',
    windowId = 'main',
    windowName = '',
    opener = null,
    windows = [],
    preserveSurface = false,
    permission = 'default',
    withHost = true,
    broadcastChannel = undefined,
  } = options;
  const host = {
    calls: [],
    events: [],
    responders: new Map(),
    pending: new Map(),
  };
  const assigned = [];
  const location = {
    href,
    get origin() {
      return new URL(this.href).origin;
    },
    get pathname() {
      return new URL(this.href).pathname;
    },
    get search() {
      return new URL(this.href).search;
    },
    get hash() {
      return new URL(this.href).hash;
    },
    assign(value) {
      const target = new URL(String(value), this.href);
      assigned.push(target.href);
      this.href = target.href;
    },
  };
  const history = {
    calls: [],
    pushState(state, title, url) {
      this.calls.push({ method: 'pushState', state, title, url: url === undefined ? undefined : String(url) });
      if (url !== undefined) {
        const target = new URL(String(url), location.href);
        if (target.origin !== location.origin) throw new Error('SecurityError');
        location.href = target.href;
      }
      return 'push-result';
    },
    replaceState(state, title, url) {
      this.calls.push({ method: 'replaceState', state, title, url: url === undefined ? undefined : String(url) });
      if (url !== undefined) {
        const target = new URL(String(url), location.href);
        if (target.origin !== location.origin) throw new Error('SecurityError');
        location.href = target.href;
      }
      return 'replace-result';
    },
  };

  const storage = new Map();
  const localStorage = {
    getItem(key) {
      return storage.has(key) ? storage.get(key) : null;
    },
    setItem(key, value) {
      storage.set(key, String(value));
    },
  };

  function receive(message) {
    window.__localHostReceive(JSON.stringify(message));
  }

  function respond(id, result) {
    host.pending.delete(id);
    receive({ kind: 'response', id, ok: true, result });
  }

  function respondError(id, name, message) {
    host.pending.delete(id);
    receive({ kind: 'response', id, ok: false, error: { name, message } });
  }

  function sendEvent(event, payload) {
    host.events.push({ event, payload });
    receive({ kind: 'event', event, payload });
  }

  const window = {
    location,
    history,
    localStorage,
    document: {
      visibilityState: 'visible',
      readyState: 'complete',
      baseURI: href,
      addEventListener() {},
    },
    navigator: {},
    addEventListener() {},
    removeEventListener() {},
    setTimeout,
    clearTimeout,
    console,
    URL,
    Blob,
    Uint8Array,
    ArrayBuffer,
    TextEncoder,
    TextDecoder,
    DOMException,
    btoa: (value) => Buffer.from(value, 'binary').toString('base64'),
    atob: (value) => Buffer.from(value, 'base64').toString('binary'),
  };
  window.window = window;
  window.self = window;
  if (broadcastChannel !== undefined) window.BroadcastChannel = broadcastChannel;

  if (withHost) {
    window.localHostBridge = {
      postMessage(raw) {
        const message = JSON.parse(raw);
        if (!message.id) return;
        const call = { id: message.id, method: message.method, params: message.params || {} };
        host.calls.push(call);
        host.pending.set(message.id, call);
        if (!host.responders.has(message.method)) return;
        const responder = host.responders.get(message.method);
        const result = typeof responder === 'function' ? responder(call.params, call) : responder;
        if (result && typeof result.then === 'function') {
          result.then((value) => respond(message.id, value));
        } else {
          queueMicrotask(() => {
            if (host.pending.has(message.id)) respond(message.id, result);
          });
        }
      },
    };
  }

  host.respond = respond;
  host.respondError = respondError;
  host.sendEvent = sendEvent;
  host.auto = (method, responder) => host.responders.set(method, responder);
  host.callsOf = (method) => host.calls.filter((call) => call.method === method);
  host.lastCall = (method) => host.callsOf(method).at(-1);

  const script = template
    .replaceAll('__INITIAL_NOTIFICATION_PERMISSION__', JSON.stringify(permission))
    .replaceAll('__PRESERVE_DESKTOP_SURFACE__', String(preserveSurface))
    .replaceAll('__WINDOW_ID__', JSON.stringify(windowId))
    .replaceAll('__WINDOW_NAME__', JSON.stringify(windowName))
    .replaceAll('__WINDOW_OPENER__', JSON.stringify(opener))
    .replaceAll('__INITIAL_WINDOWS__', JSON.stringify(windows));

  host.auto('window.setLocation', null);
  host.auto('window.openExternal', null);
  host.auto('window.focus', null);
  host.auto('window.close', null);

  const context = vm.createContext(window);
  if (withHost) vm.runInContext(script, context);
  return { window, host, location, history, assigned, storage };
}

const flush = () => new Promise((resolve) => setImmediate(resolve));
const local = (path) => `http://127.0.0.1:3100${path}`;

function installOpenHost(host) {
  const records = new Map();
  host.auto('window.open', (params) => {
    let record = params.existingId ? records.get(params.existingId) : null;
    if (!record) {
      record = {
        windowId: params.windowId,
        name: params.name,
        href: params.url || 'about:blank',
        closed: false,
      };
      records.set(record.windowId, record);
    } else {
      if (params.name) record.name = params.name;
      if (params.url) record.href = params.url;
    }
    return { ...record };
  });
  return records;
}

test('history wrappers preserve desktop surface and report location', async () => {
  const page = createPage({
    href: local('/?surface=desktop'),
    preserveSurface: true,
  });
  const { window, host, location, history } = page;

  const pushed = window.history.pushState({ tab: 1 }, '', '/session/abc?x=1#detail');
  await flush();
  assert.equal(pushed, 'push-result');
  assert.equal(location.href, local('/session/abc?x=1&surface=desktop#detail'));
  assert.equal(history.calls.at(-1).url, local('/session/abc?x=1&surface=desktop#detail'));
  assert.equal(host.lastCall('window.setLocation').params.url, location.href);

  const replaced = window.history.replaceState({ tab: 2 }, '', '/panel?surface=mobile&contextWindow=o');
  await flush();
  assert.equal(replaced, 'replace-result');
  assert.equal(location.href, local('/panel?surface=desktop&contextWindow=o'));
  assert.equal(host.lastCall('window.setLocation').params.url, location.href);

  const beforeCount = host.callsOf('window.setLocation').length;
  window.history.pushState({ tab: 3 }, '');
  await flush();
  assert.equal(host.callsOf('window.setLocation').length, beforeCount + 1);
  assert.equal(history.calls.at(-1).url, undefined);

  assert.throws(() => window.history.pushState({}, '', 'https://example.com/outside'));
  await flush();
  assert.equal(host.callsOf('window.setLocation').length, beforeCount + 1);
  assert.equal(location.href, local('/panel?surface=desktop&contextWindow=o'));
});

test('history wrappers keep ordinary origins and report replacement state', async () => {
  const page = createPage({ href: local('/') });
  const { window, host, location } = page;

  window.history.replaceState(null, '', '/sessions?q=needle#top');
  await flush();

  assert.equal(location.href, local('/sessions?q=needle#top'));
  assert.equal(host.lastCall('window.setLocation').params.url, local('/sessions?q=needle#top'));
});

test('window.open tracks same-origin proxies and external links stay outside', async () => {
  const page = createPage({ href: local('/') });
  const { window, host, location } = page;

  const proxy = window.open('/context?session=s1', 'context-window');
  assert.notEqual(proxy, null);
  assert.equal(proxy.closed, false);
  assert.equal(proxy.location.href, local('/context?session=s1'));
  const opened = host.lastCall('window.open');
  assert.equal(opened.params.name, 'context-window');
  assert.equal(opened.params.url, local('/context?session=s1'));
  assert.equal(opened.params.existingId, undefined);
  const windowId = opened.params.windowId;
  assert.match(windowId, /^w-/);

  host.respond(opened.id, {
    windowId,
    name: 'context-window',
    href: local('/context?session=s1&surface=desktop'),
    closed: false,
  });
  await flush();
  assert.equal(proxy.location.href, local('/context?session=s1&surface=desktop'));

  assert.equal(window.open('https://example.com/article', '_blank'), null);
  assert.equal(host.lastCall('window.openExternal').params.url, 'https://example.com/article');
  assert.equal(window.open('mailto:test@example.com'), null);
  assert.equal(host.lastCall('window.openExternal').params.url, 'mailto:test@example.com');
  assert.equal(window.open('javascript:alert(1)'), null);
  assert.equal(window.open('https://example.com/second', '_blank'), null);
  assert.equal(host.lastCall('window.openExternal').params.url, 'https://example.com/second');
  assert.equal(host.callsOf('window.open').length, 1);

  const selfResult = window.open('/self?x=1', '_self');
  assert.equal(selfResult.location.href, local('/self?x=1'));
  assert.deepEqual(page.assigned, [local('/self?x=1')]);
  assert.equal(host.callsOf('window.open').length, 1);
  assert.equal(location.href, local('/self?x=1'));
});

test('named windows reuse the same proxy and closed proxies are replaced', async () => {
  const page = createPage({ href: local('/') });
  const { window, host } = page;
  installOpenHost(host);

  const first = window.open('/one', 'panel');
  await flush();
  const firstId = host.lastCall('window.open').params.windowId;
  const reused = window.open('/two', 'panel');
  assert.equal(reused, first);
  const reuseCall = host.lastCall('window.open');
  assert.equal(reuseCall.params.existingId, firstId);
  assert.equal(reuseCall.params.url, local('/two'));
  assert.equal(reuseCall.params.name, 'panel');
  await flush();
  assert.equal(first.location.href, local('/two'));

  const blankReuse = window.open('', 'panel');
  assert.equal(blankReuse, first);
  const blankCall = host.lastCall('window.open');
  assert.equal(blankCall.params.existingId, firstId);
  assert.equal(blankCall.params.url, '');
  await flush();
  assert.equal(first.location.href, local('/two'));

  host.sendEvent('window.closed', { windowId: firstId, name: 'panel', href: local('/two'), closed: true });
  assert.equal(first.closed, true);

  const replacement = window.open('/three', 'panel');
  assert.notEqual(replacement, first);
  const replacementCall = host.lastCall('window.open');
  assert.equal(replacementCall.params.existingId, undefined);
  assert.notEqual(replacementCall.params.windowId, firstId);
  await flush();
});

test('window proxy location, focus, and close requests stay scoped to the proxy', async () => {
  const page = createPage({ href: local('/') });
  const { window, host } = page;
  installOpenHost(host);

  const proxy = window.open('/popup?session=1', 'popup');
  await flush();
  const proxyId = host.lastCall('window.open').params.windowId;
  const baseOpenCalls = host.callsOf('window.open').length;

  proxy.location.href = '/popup?session=2';
  await flush();
  let navCall = host.lastCall('window.open');
  assert.equal(host.callsOf('window.open').length, baseOpenCalls + 1);
  assert.equal(navCall.params.existingId, proxyId);
  assert.equal(navCall.params.url, local('/popup?session=2'));

  proxy.location.assign('/popup?session=3');
  await flush();
  navCall = host.lastCall('window.open');
  assert.equal(navCall.params.existingId, proxyId);
  assert.equal(navCall.params.url, local('/popup?session=3'));

  proxy.location.replace('/popup?session=4');
  await flush();
  navCall = host.lastCall('window.open');
  assert.equal(navCall.params.existingId, proxyId);
  assert.equal(navCall.params.url, local('/popup?session=4'));

  const countBeforeForeign = host.callsOf('window.open').length;
  proxy.location.href = 'https://example.com/escape';
  assert.equal(proxy.location.href, local('/popup?session=4'));
  assert.equal(host.callsOf('window.open').length, countBeforeForeign);

  proxy.focus();
  await flush();
  assert.equal(host.lastCall('window.focus').params.targetId, proxyId);

  host.sendEvent('window.location', {
    windowId: proxyId,
    name: 'popup',
    href: local('/popup?session=5'),
    closed: false,
  });
  assert.equal(proxy.location.href, local('/popup?session=5'));

  const closePromise = proxy.close();
  await flush();
  assert.equal(host.lastCall('window.close').params.targetId, proxyId);
  await closePromise;
  await flush();
  assert.equal(proxy.closed, true);

  const focusCalls = host.callsOf('window.focus').length;
  proxy.focus();
  proxy.close();
  await flush();
  assert.equal(host.callsOf('window.focus').length, focusCalls);
});

test('initial opener and child windows expose reusable proxies', async () => {
  const parent = createPage({
    href: local('/?surface=desktop'),
    windows: [{ id: 'w-child', name: 'context-window', href: local('/?contextWindow=owner&surface=desktop') }],
  });
  const child = parent.window.open('', 'context-window');
  const reuse = parent.host.lastCall('window.open');
  assert.equal(reuse.params.existingId, 'w-child');
  assert.equal(reuse.params.url, '');
  assert.equal(reuse.params.name, 'context-window');
  assert.equal(child.location.href, local('/?contextWindow=owner&surface=desktop'));

  const popup = createPage({
    href: local('/?contextWindow=owner&surface=desktop'),
    windowId: 'w-child',
    windowName: 'context-window',
    opener: { id: 'main', name: '', href: local('/?surface=desktop') },
    preserveSurface: true,
  });
  assert.equal(popup.window.name, 'context-window');
  popup.window.name = 'renamed';
  assert.equal(popup.window.name, 'renamed');
  assert.notEqual(popup.window.opener, null);
  popup.window.opener.focus();
  await flush();
  assert.equal(popup.host.lastCall('window.focus').params.targetId, 'main');
});

test('host shim leaves native BroadcastChannel and page globals untouched', () => {
  const sentinel = function BroadcastChannel(name) {
    this.name = name;
  };
  const page = createPage({
    href: local('/?contextWindow=owner'),
    windowId: 'w-child',
    opener: { id: 'main', name: '', href: local('/') },
    broadcastChannel: sentinel,
  });
  const windowWithChannel = page.window;
  assert.equal(windowWithChannel.BroadcastChannel, sentinel);
  const channel = new windowWithChannel.BroadcastChannel('openchamber.context-window');
  assert.equal(channel.name, 'openchamber.context-window');
  assert.equal(page.window.opener.closed, false);
  assert.equal(typeof page.window.PushManager, 'function');
});

test('shim does nothing when the host bridge is absent', () => {
  const page = createPage({ withHost: false });
  assert.equal(page.window.__localHostInstalled, undefined);
  assert.equal(page.window.Notification, undefined);
  assert.equal(page.window.PushManager, undefined);
});
