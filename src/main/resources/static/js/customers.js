(() => {
  // 이력과 후속 업무는 현장을 열 때 이미 받은 목록에서 바로 골라 본다.
  function prepareFilters(panel, selector, groupName, labels, category) {
    if (!panel) return;
    const rows = [...panel.querySelectorAll(selector)];
    let toolbar = panel.querySelector('.record-filters');
    if (!rows.length) {
      toolbar?.remove();
      return;
    }
    if (!toolbar) {
      toolbar = document.createElement('div');
      toolbar.className = 'record-filters';
      toolbar.setAttribute('role', 'group');
      toolbar.setAttribute('aria-label', groupName);
      panel.querySelector('.panel-heading').after(toolbar);
    }
    const counts = [rows.length, 0, 0];
    for (const row of rows) counts[category(row)]++;
    const show = index => {
      toolbar.dataset.selected = index;
      for (const row of rows) row.hidden = index !== 0 && category(row) !== index;
      Array.from(toolbar.children).forEach((button, i) => button.setAttribute('aria-pressed', String(index === i)));
    };
    const buttons = labels.map((label, i) => {
      const button = document.createElement('button');
      button.type = 'button';
      button.textContent = label + ' ' + counts[i];
      button.disabled = !counts[i];
      button.addEventListener('click', () => show(i));
      return button;
    });
    toolbar.replaceChildren(...buttons);
    const previous = Number(toolbar.dataset.selected);
    show(counts[previous] ? previous : 0);
  }

  function init(target) {
    const workspace = document.querySelector('.customer-workspace, .customer-detail');
    if (!workspace) return;
    if (target.id === 'project-selection') {
      workspace.classList.add('mobile-selection');
      workspace.querySelector('.workspace-split').classList.add('has-selection');
      for (const link of workspace.querySelectorAll('.directory-link')) {
        if (link.dataset.project === target.dataset.project) link.setAttribute('aria-current', 'true');
        else link.removeAttribute('aria-current');
      }
      if (matchMedia('(max-width:940px)').matches || target.getBoundingClientRect().top < 0) {
        target.scrollIntoView({ block: 'start' });
      }
      if (matchMedia('(max-width:940px)').matches) target.focus({ preventScroll: true });
    }
    if (target.id !== 'task-results') {
      prepareFilters(workspace.querySelector('.project-history'), '.history-events > li', '현장 이력 필터',
        ['전체', '상담', '단계 변경'], row => row.classList.contains('history-contact') ? 1 : 2);
    }
    prepareFilters(workspace.querySelector('.task-panel'), '.task-list > li', '후속 업무 필터',
      ['전체', '진행 중', '완료'], row => row.classList.contains('is-complete') ? 2 : 1);
  }

  document.addEventListener('cms:updated', event => init(event.detail.target));
  init(document.getElementById('main'));
})();
