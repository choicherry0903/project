// Run with node --test src/test/js/login-feedback.test.js
const { test } = require('node:test');
const assert = require('node:assert/strict');
const { readFileSync } = require('node:fs');
const { join } = require('node:path');
const { runInNewContext } = require('node:vm');

const html = readFileSync(join(__dirname, '../../main/resources/templates/auth/login.html'), 'utf8');
const script = html.match(/<script>([\s\S]*?)<\/script>/)[1];
const key = 'cms.login.start';

function loginPage(storage = new Map()) {
  const handlers = {}, timers = new Map(), button = {}, status = {}, retry = {}, alert = {};
  const form = {
    querySelector(selector) { assert.equal(selector, 'button'); return button; },
    setAttribute(name, value) { this[name] = value; },
    removeAttribute(name) { delete this[name]; },
    addEventListener(type, handler) { handlers[type] = handler; }
  };
  const navigator = { onLine: true };
  const document = {
    querySelector: selector => ({ '.login-form': form, '.login-alert': alert })[selector],
    getElementById: id => ({ 'login-status': status, 'login-retry': retry })[id]
  };
  runInNewContext(script, {
    document, navigator,
    get sessionStorage() {
      if (!storage) throw Error('storage disabled');
      return { setItem: (k, v) => storage.set(k, v), removeItem: k => storage.delete(k) };
    },
    window: { addEventListener(type, handler) { handlers[type] = handler; } },
    setTimeout(fn, delay) { timers.set(delay, fn); return delay; },
    clearTimeout(id) { timers.delete(id); }
  });
  function submit() {
    const event = { preventDefault() { this.defaultPrevented = true; } };
    handlers.submit(event);
    return !event.defaultPrevented;
  }
  return { form, button, status, retry, handlers, timers, storage, navigator, submit };
}

test('first submit uses the native form and records only a timestamp, duplicate submits are blocked', () => {
  const page = loginPage();
  assert.ok(page.submit());
  assert.equal(page.form['aria-busy'], 'true');
  assert.equal(page.button.disabled, true);
  assert.equal(page.button.textContent, '로그인 중…');
  assert.deepEqual([...page.storage.keys()], [key]);
  assert.match(page.storage.get(key), /^\d{13}$/);
  assert.equal(page.submit(), false);
  page.timers.get(3000)();
  assert.match(page.status.textContent, /기다려/);
  page.timers.get(15000)();
  assert.equal(page.retry.hidden, false);
  assert.equal(page.submit(), false);
});

test('offline submits can retry when online and a restored page is never stuck busy', () => {
  const page = loginPage(new Map([[key, 'old']]));
  assert.equal(page.storage.has(key), false);
  page.navigator.onLine = false;
  assert.equal(page.submit(), false);
  assert.match(page.status.textContent, /연결/);
  assert.equal(page.storage.has(key), false);
  page.navigator.onLine = true;
  assert.ok(page.submit());
  page.handlers.offline();
  assert.equal(page.retry.hidden, false);
  page.handlers.pageshow({ persisted: true });
  assert.equal(page.storage.has(key), false);
  assert.equal(page.timers.size, 0);
  assert.equal(page.form['aria-busy'], undefined);
  assert.equal(page.retry.hidden, true);
  assert.ok(page.submit());
});

test('login works when the browser blocks session storage', () => {
  const page = loginPage(null);
  assert.ok(page.submit());
  assert.equal(page.submit(), false);
});
