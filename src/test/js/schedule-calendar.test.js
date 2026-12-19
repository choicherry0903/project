// Run with node --test src/test/js/schedule-calendar.test.js
const { test } = require('node:test');
const assert = require('node:assert/strict');
const { readFileSync } = require('node:fs');
const { join } = require('node:path');
const { runInNewContext } = require('node:vm');

const html = readFileSync(join(__dirname, '../../main/resources/templates/schedule/calendar.html'), 'utf8');
const script = html.match(/<script>([\s\S]*?)<\/script>/)[1];

function calendar(mobile) {
  const handlers = {};
  const project = { focus() { this.focused = true; } };
  const form = {
    elements: { date: {}, view: {}, projectId: project, worker: {} },
    closest: () => ({ classList: { remove() {} } }),
  };
  const page = {
    options: { open: true },
    replace(view, replaceMain = false) {
      if (replaceMain) this.options = { open: true };
      this.vacancies = view === 'month'
        ? { checked: false, closest: selector => selector === '.sched-vacancies' }
        : null;
      this.grid = {
        dataset: { view, date: '2026-12-01' },
        querySelector: selector => selector === '.sched-vacancies input' ? this.vacancies : null,
      };
      handlers['cms:updated']?.();
    },
  };
  page.replace('month');
  const document = {
    addEventListener(type, listener) { handlers[type] = listener; },
    getElementById: id => ({ 'schedule-grid': page.grid, projectId: project })[id],
    querySelector: selector => ({ '.sched-options': page.options, '.sched-filter': form })[selector],
  };
  runInNewContext(script, { document, window: { matchMedia: () => ({ matches: mobile }) } });
  return { page, project, handlers };
}

test('mobile calendar keeps the vacant dates preference through month, week, day and filter changes', () => {
  const { page, handlers } = calendar(true);
  assert.equal(page.vacancies.checked, false);
  page.vacancies.checked = true;
  handlers.input({ target: page.vacancies });
  page.replace('month');
  assert.equal(page.vacancies.checked, true);
  page.replace('week');
  page.replace('day');
  page.replace('month', true);
  assert.equal(page.vacancies.checked, true);
  page.vacancies.checked = false;
  handlers.input({ target: page.vacancies });
  page.replace('month');
  assert.equal(page.vacancies.checked, false);
});

test('mobile filters keep their state after replacement and the project link opens them', () => {
  const { page, project, handlers } = calendar(true);
  assert.equal(page.options.open, false);
  page.replace('month', true);
  assert.equal(page.options.open, false);
  handlers.click({ target: { closest: selector => selector === 'a[href="#projectId"]' } });
  assert.equal(page.options.open, true);
  assert.equal(project.focused, true);
  page.replace('week', true);
  assert.equal(page.options.open, true);
  page.options.open = false;
  page.replace('month', true);
  assert.equal(page.options.open, false);
});

test('desktop filters start and stay open', () => {
  const { page } = calendar(false);
  assert.equal(page.options.open, true);
  page.replace('month', true);
  assert.equal(page.options.open, true);
});
