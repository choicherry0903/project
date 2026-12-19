(() => {
  const home = document.querySelector('.dashboard');
  if (!home || !window.fetch || !window.AbortController) return;

  const list = () => home.querySelector('#work-list');
  const message = document.getElementById('dashboard-message');
  const pending = new Map();
  const openedAt = Date.now();
  const refreshed = new WeakMap();
  const refreshAfter = 60000;
  let saving = false;
  let dismiss;

  function notify(text, retry) {
    clearTimeout(dismiss);
    message.textContent = text;
    if (retry) {
      const link = document.createElement('a');
      link.href = retry;
      link.textContent = '다시 열기';
      message.append(' ', link);
    } else {
      dismiss = setTimeout(() => message.replaceChildren(), 3000);
    }
  }

  // Keep ordinary links usable for new tabs and let each panel keep its own selection.
  function destination(link) {
    const url = new URL(location.href);
    const panel = link.closest('[data-panel]');
    if (panel) {
      const key = panel.dataset.panel;
      const value = link.dataset.filter;
      if (!value || link.getAttribute('aria-expanded') === 'true') url.searchParams.delete(key);
      else url.searchParams.set(key, value);
      url.hash = panel.id;
    } else {
      const params = new URL(link.href).searchParams;
      for (const key of ['view', 'mine']) {
        if (params.has(key)) url.searchParams.set(key, params.get(key));
        else url.searchParams.delete(key);
      }
      url.hash = 'work-list';
    }
    return url;
  }

  const links = '[data-filter], [data-close], .work-stat, .work-tabs a, .work-scope a';
  function syncLinks() {
    home.querySelectorAll(links).forEach(link => { link.href = destination(link); });
  }

  function remember(url) {
    if (url.href !== location.href) history.pushState(null, '', url);
    syncLinks();
  }

  function cancel(key) {
    pending.get(key)?.abort();
    pending.delete(key);
  }

  async function load(key, element, endpoint, url, apply, card) {
    cancel(key);
    const controller = new AbortController();
    pending.set(key, controller);
    const timeout = setTimeout(() => controller.abort(), 20000);
    element.setAttribute('aria-busy', 'true');
    card?.setAttribute('aria-busy', 'true');
    controller.signal.addEventListener('abort', () => card?.removeAttribute('aria-busy'));
    try {
      const response = await fetch(endpoint, { signal: controller.signal, cache: 'no-store' });
      if (pending.get(key) !== controller) return;
      if (response.redirected || [401, 403].includes(response.status)) {
        location.assign(home.dataset.login);
        return;
      }
      if (!response.ok) throw new Error();
      const fragment = document.createElement('template');
      fragment.innerHTML = await response.text();
      if (pending.get(key) === controller) apply(fragment.content);
    } catch {
      if (pending.get(key) === controller) notify('불러오지 못했습니다. 이전 내용을 유지합니다.', url);
    } finally {
      clearTimeout(timeout);
      if (pending.get(key) === controller) {
        pending.delete(key);
        element.removeAttribute('aria-busy');
        card?.removeAttribute('aria-busy');
      }
    }
  }

  function showPanel(panel, url, click) {
    const key = panel.dataset.panel;
    cancel(key);
    panel.removeAttribute('aria-busy');
    const value = url.searchParams.get(key);
    const details = Array.from(panel.querySelectorAll('[data-detail]'));
    const selected = details.find(item => item.dataset.detail === value);
    const previous = panel.querySelector('[aria-expanded="true"]');
    const stale = Date.now() - (refreshed.get(panel) ?? openedAt) >= refreshAfter;
    if (selected && (!selected.firstElementChild || (click && stale))) {
      const endpoint = new URL(home.dataset.status, location.href);
      endpoint.search = url.search;
      endpoint.searchParams.set('panel', key);
      load(key, panel, endpoint, url, fragment => {
        const updated = fragment.getElementById(panel.id);
        const active = updated?.querySelector('[aria-expanded="true"]');
        if (active?.dataset.filter !== value) throw new Error();
        const focused = panel.contains(document.activeElement);
        refreshed.set(updated, Date.now());
        panel.replaceWith(updated);
        if (click) remember(destination(click));
        else syncLinks();
        if (focused) active.focus({ preventScroll: true });
      });
      return;
    }
    const target = click && destination(click);
    details.forEach(item => { item.hidden = item !== selected; });
    panel.querySelectorAll('[data-filter]').forEach(link => {
      link.setAttribute('aria-expanded', String(link.dataset.filter === value));
    });
    if (click?.hasAttribute('data-close')) previous?.focus({ preventScroll: true });
    if (target) remember(target);
    else syncLinks();
  }

  function showTasks(url, click) {
    const current = list();
    cancel('tasks');
    current.removeAttribute('aria-busy');
    const view = url.searchParams.get('view') || 'open';
    const mine = url.searchParams.get('mine') || 'false';
    const fromCard = click?.classList.contains('work-stat');
    const focusList = () => {
      list().focus({ preventScroll: true });
      list().scrollIntoView({ block: 'start' });
    };
    if (view === current.dataset.view && mine === current.dataset.mine) {
      if (fromCard) focusList();
      return;
    }
    const endpoint = new URL(home.dataset.tasks, location.href);
    endpoint.search = new URLSearchParams({ view, mine });
    load('tasks', current, endpoint, url, fragment => {
      const next = fragment.getElementById('work-list');
      const stats = fragment.getElementById('work-stats');
      if (!next || !stats) throw new Error();
      const focused = click && document.activeElement === click;
      const scope = click?.closest('.work-scope') ? '.work-scope' : '.work-tabs';
      const target = click && destination(click);
      current.replaceWith(next);
      home.querySelector('#work-stats').replaceWith(stats);
      if (target) remember(target);
      else syncLinks();
      if (fromCard) focusList();
      else if (focused) next.querySelector(scope + ' [aria-current]')?.focus({ preventScroll: true });
    }, fromCard ? click : null);
  }

  home.addEventListener('click', event => {
    const link = event.target.closest(links);
    if (!link || event.defaultPrevented || event.button !== 0 || event.ctrlKey || event.metaKey ||
        event.shiftKey || event.altKey || link.target || link.hasAttribute('download')) return;
    event.preventDefault();
    const panel = link.closest('[data-panel]');
    if (panel) showPanel(panel, destination(link), link);
    else if (!saving) showTasks(destination(link), link);
    else notify('업무를 저장하고 있습니다.');
  });

  function restore() {
    const url = new URL(location.href);
    home.querySelectorAll('[data-panel]').forEach(panel => showPanel(panel, url));
    if (!saving) showTasks(url);
  }
  window.addEventListener('popstate', restore);

  // Keep the existing CSRF token, version check and redirect. Never retry a write automatically.
  home.addEventListener('submit', async event => {
    const form = event.target;
    if (!form.matches('.work-tools form')) return;
    event.preventDefault();
    if (saving) return;
    saving = true;
    cancel('tasks');
    list().setAttribute('aria-busy', 'true');
    const button = form.querySelector('button');
    button.disabled = true;
    const controller = new AbortController();
    const timeout = setTimeout(() => controller.abort(), 30000);
    try {
      const response = await fetch(form.action, {
        method: 'POST', body: new URLSearchParams(new FormData(form)), signal: controller.signal
      });
      if ([401, 403].includes(response.status) || new URL(response.url).pathname === home.dataset.login) {
        location.assign(home.dataset.login);
        return;
      }
      if (!response.ok) throw new Error();
      const page = new DOMParser().parseFromString(await response.text(), 'text/html');
      if (page.querySelector('.task-conflict')) {
        notify('다른 직원이 먼저 변경했습니다. 최신 내용을 확인해 주세요.', location.href);
        return;
      }
      if (!response.redirected || !page.querySelector('#work-list')) throw new Error();
      for (const selector of ['#work-stats', '#work-list', '.work-side', '.brief-strip']) {
        const updated = page.querySelector(selector);
        if (updated) home.querySelector(selector)?.replaceWith(updated);
      }
      syncLinks();
      list().focus({ preventScroll: true });
      notify(button.textContent === '재개' ? '업무를 재개했습니다.' : '업무를 완료했습니다.');
    } catch {
      notify('처리 결과를 확인할 수 없습니다. 목록을 다시 확인해 주세요.', location.href);
    } finally {
      clearTimeout(timeout);
      saving = false;
      button.disabled = false;
      list().removeAttribute('aria-busy');
      showTasks(new URL(location.href));
    }
  });

  syncLinks();
})();
