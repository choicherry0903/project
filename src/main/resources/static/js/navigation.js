(() => {
  if (!window.fetch || !window.AbortController || !window.history.pushState) return;

  // Only explicitly marked forms and links opt in. Ordinary links still work in new tabs.
  const byId = id => document.getElementById(id);
  const customerPaths = ['/customers', '/customers/detail'];
  const pageKey = url => url.pathname + url.search;
  let current = new URL(location.href);
  let pending;
  let debounce;
  let dismiss;
  let composing = false;
  const status = document.createElement('div');
  status.className = 'cms-feedback';
  status.setAttribute('role', 'status');
  status.setAttribute('aria-live', 'polite');
  document.body.append(status);

  // These panels already contain every row. Filter their current snapshot without another request.
  function prepareRowSearch(root, previous) {
    const bar = root.querySelector('[data-search-rows]');
    if (!bar) return;
    const rows = [...bar.parentElement.querySelectorAll(bar.dataset.searchRows)];
    if (rows.length < 2) return;
    const query = bar.querySelector('input[type=search]');
    const toggle = bar.querySelector('input[type=checkbox]');
    if (previous) {
      query.value = previous.querySelector('input[type=search]').value;
      toggle.checked = previous.querySelector('input[type=checkbox]').checked;
    }
    const normalize = value => value.toLowerCase().replace(/\s+/g, '');
    const labels = rows.map(row => normalize(row.textContent));
    function filter() {
      const word = normalize(query.value);
      let count = 0;
      rows.forEach((row, index) => {
        row.hidden = !labels[index].includes(word) || (toggle.checked && !row.classList.contains(bar.dataset.flag));
        if (!row.hidden) count++;
      });
      bar.querySelector('[role=status]').textContent = count ? count + ' / ' + rows.length + '건' : '검색 결과 없음';
    }
    bar.addEventListener('input', filter);
    bar.querySelector('button').addEventListener('click', () => {
      query.value = '';
      toggle.checked = false;
      filter();
      query.focus();
    });
    bar.hidden = false;
    filter();
  }
  prepareRowSearch(document);

  function message(text, link, label) {
    clearTimeout(dismiss);
    status.replaceChildren(text);
    if (link) {
      const retry = document.createElement('a');
      retry.href = link;
      retry.textContent = label;
      const close = document.createElement('button');
      close.type = 'button';
      close.textContent = '닫기';
      close.onclick = () => status.replaceChildren();
      status.append(retry, close);
    } else {
      dismiss = setTimeout(() => status.replaceChildren(), 2800);
    }
  }

  function canNavigate(url) {
    return url.origin === location.origin && (url.pathname === current.pathname ||
      (customerPaths.includes(current.pathname) && customerPaths.includes(url.pathname)));
  }

  function syncPage(url) {
    const main = byId('main');
    if (main.dataset.title) document.title = main.dataset.title + ' | 지붕과벽 CMS';
    if (!customerPaths.includes(url.pathname)) return;
    for (const link of document.querySelectorAll('.sidebar nav a')) {
      const active = link.pathname === url.pathname;
      link.classList.toggle('active', active);
      if (active) link.setAttribute('aria-current', 'page');
      else link.removeAttribute('aria-current');
    }
  }

  function restoreFocus(old, next, source) {
    const active = document.activeElement;
    if (!old.contains(active)) return null;
    if (active.id) {
      const replacement = next.querySelector('#' + CSS.escape(active.id));
      if (replacement) return replacement;
    }
    if (active.name) return next.querySelector('[name="' + CSS.escape(active.name) + '"]');
    if (active === source && source.hasAttribute('aria-label')) {
      return next.querySelector('[aria-label="' + CSS.escape(source.getAttribute('aria-label')) + '"]');
    }
    if (active === source && active.matches('a')) {
      return [...next.querySelectorAll('a')].find(a => a.href === active.href);
    }
    return null;
  }

  function focus(element) {
    if (!element) return;
    if (element.tabIndex < 0 && !element.hasAttribute('tabindex')) element.tabIndex = -1;
    element.focus({ preventScroll: true });
  }

  function cancelRead() {
    if (!pending || pending.write) return;
    pending.cancelled = true;
    pending.controller.abort();
    status.replaceChildren();
  }

  // A single request owns the current view. Superseded reads can never replace a newer result.
  async function update(url, id, source, mode = 'push') {
    clearTimeout(debounce);
    if (pending?.write) {
      message('처리 중입니다. 잠시만 기다려 주세요.');
      return;
    }
    cancelRead();
    const old = byId(id);
    const write = source?.method === 'post';
    if (!old) {
      if (!write) location.assign(url);
      return;
    }
    const controller = new AbortController();
    const request = { controller, write, id };
    pending = request;
    const options = {
      signal: controller.signal, cache: 'no-store', mode: 'same-origin',
      headers: { 'X-Cms-Fragment': id }
    };
    const disabled = [];
    if (write) {
      options.method = 'POST';
      options.body = new URLSearchParams(new FormData(source));
      for (const control of source.querySelectorAll('button:enabled,input:enabled,select:enabled,textarea:enabled')) {
        control.disabled = true;
        disabled.push(control);
      }
    }
    clearTimeout(dismiss);
    status.replaceChildren();
    old.setAttribute('aria-busy', 'true');
    document.body.classList.add('cms-loading');
    const timer = setTimeout(() => controller.abort(), write ? 65000 : 25000);
    const waiting = setTimeout(() => {
      if (pending === request) status.textContent = source?.dataset.wait || '불러오는 중입니다…';
    }, 450);
    try {
      const response = await fetch(url, options);
      if (pending !== request || request.cancelled) return;
      if (response.status === 401 || response.status === 403 || new URL(response.url).pathname === '/login') {
        location.assign('/login');
        return;
      }
      if (!response.ok || response.redirected) throw new Error();
      const tpl = document.createElement('template');
      tpl.innerHTML = await response.text();
      if (pending !== request || request.cancelled) return;
      const next = tpl.content.getElementById(id);
      if (!next) {
        if (tpl.content.querySelector('.task-conflict')) {
          message('다른 직원이 먼저 변경했습니다.', current, '최신 내용 확인');
          return;
        }
        throw new Error();
      }
      const active = document.activeElement;
      const refocus = restoreFocus(old, next, source);
      const typing = active.matches('input[type=search]') && refocus?.matches('input[type=search]');
      const cursor = typing && [active.selectionStart, active.selectionEnd];
      const changedPage = !write && current.pathname !== url.pathname;
      prepareRowSearch(next, changedPage ? null : old.querySelector('[data-search-rows]'));
      old.replaceWith(next);
      if (!write) {
        if (mode !== 'pop' && location.href !== url.href) {
          // Consecutive keystrokes form one history entry.
          const editing = mode === 'search' && history.state?.search === url.pathname;
          history[editing ? 'replaceState' : 'pushState'](mode === 'search' ? { search: url.pathname } : null, '', url);
        }
        current = url;
        syncPage(url);
      } else if (next.dataset.viewUrl && pageKey(current) === pageKey(location)) {
        // Use only the server's GET URL. The question and form fields stay out of browser history.
        const view = new URL(next.dataset.viewUrl, location.href);
        if (view.origin === location.origin) {
          history.replaceState(null, '', view);
          current = view;
        }
      }
      status.replaceChildren();
      document.dispatchEvent(new CustomEvent('cms:updated', {
        detail: { target: next, url: current, source, mode }
      }));
      if (mode !== 'pop') {
        focus(byId(source?.dataset.focus) || (changedPage ? next : refocus));
        if (typing) {
          if (mode === 'search') refocus.value = active.value;
          refocus.setSelectionRange(...cursor);
        }
        const anchor = source?.dataset.scroll || (!write && url.hash.slice(1));
        if (anchor) byId(anchor)?.scrollIntoView({ block: 'start' });
        else if (changedPage) window.scrollTo(0, 0);
      }
      if (source?.dataset.success) message(source.dataset.success);
    } catch {
      if (pending !== request || request.cancelled) return;
      if (mode === 'pop') {
        location.replace(url);
      } else if (write) {
        message('처리 결과를 확인할 수 없습니다. 다시 보내기 전에 최신 상태를 확인해 주세요.', current, '화면 확인');
      } else {
        document.dispatchEvent(new CustomEvent('cms:failed', { detail: { target: old } }));
        message('불러오지 못해 기존 화면을 유지했습니다.', url, '다시 열기');
      }
    } finally {
      clearTimeout(timer);
      clearTimeout(waiting);
      disabled.forEach(control => { control.disabled = false; });
      if (pending === request) {
        pending = null;
        document.body.classList.remove('cms-loading');
        old.removeAttribute('aria-busy');
        if (write && pageKey(current) !== pageKey(location)) restore();
      } else if (old !== byId(pending?.id)) {
        old.removeAttribute('aria-busy');
      }
    }
  }

  document.addEventListener('click', event => {
    const a = event.target.closest('a[data-async]');
    if (!a || event.defaultPrevented || event.button !== 0 || event.ctrlKey || event.metaKey ||
        event.altKey || event.shiftKey || a.target || a.hasAttribute('download')) return;
    const url = new URL(a.href);
    if (!canNavigate(url)) return;
    event.preventDefault();
    update(url, a.dataset.async || 'main', a);
  });

  function search(form, mode) {
    const url = new URL(form.action);
    url.search = new URLSearchParams(new FormData(form));
    update(url, form.dataset.async || 'main', form, mode);
  }

  document.addEventListener('submit', event => {
    const form = event.target;
    if (event.defaultPrevented || !form.matches('form[data-async]') || form.target) return;
    const url = new URL(form.action);
    if (form.method === 'post' && url.origin === location.origin && byId(form.dataset.async || 'main')) {
      event.preventDefault();
      update(url, form.dataset.async || 'main', form);
    } else if (form.method === 'get' && canNavigate(url)) {
      event.preventDefault();
      search(form, 'push');
    }
  });

  const auto = 'form[data-async][method=get] [data-auto-submit]';
  function inputChanged(event) {
    const field = event.target;
    if (!field.matches(auto) || field.type !== 'search') return;
    clearTimeout(debounce);
    cancelRead();
    if (composing || event.isComposing) return;
    debounce = setTimeout(() => {
      if (field.isConnected && field.form.checkValidity()) search(field.form, 'search');
    }, 400);
  }
  document.addEventListener('compositionstart', e => {
    if (e.target.matches(auto)) { composing = true; inputChanged(e); }
  });
  document.addEventListener('compositionend', e => {
    composing = false;
    inputChanged(e);
  });
  document.addEventListener('input', inputChanged);
  document.addEventListener('change', e => {
    if (e.target.matches(auto) && e.target.type !== 'search') e.target.form.requestSubmit();
  });

  function restore() {
    if (pending?.write) return;
    clearTimeout(debounce);
    const url = new URL(location.href);
    if (pageKey(current) !== pageKey(url)) update(url, byId('main').dataset.historyTarget || 'main', null, 'pop');
    else cancelRead();
  }
  window.addEventListener('popstate', restore);
})();
