import assert from 'node:assert/strict';

// Minimal DOM: enough for admin-keys.js, which only uses createElement/textContent/append.
class Element {
  constructor(tag) { this.tag = tag; this.children = []; this.dataset = {}; this.textContent = ''; this.style = {}; this.attributes = {}; }
  setAttribute(name, value) { this.attributes[name] = value; }
  append(...nodes) { this.children.push(...nodes); }
  buttons() { return this.children.flatMap(child => child.tag === 'button' ? [child] : child.buttons ? child.buttons() : []); }
}
globalThis.document = { createElement: tag => new Element(tag) };
const { card, matches, sorted, statusLabels } = await import('../web/admin-keys.js');

const settings = { createdAt: 1, expiresAt: 0, maximumTokens: 512, dailyTokenLimit: 1000, usageDay: 0, usedTokens: 0, requestCount: 0, promptTokens: 0, completionTokens: 0, lastUsedAt: 0, revokedAt: 0 };
const key = (status, extra = {}) => ({ id: status, userId: `<b>${status}</b>`, status, level: 'NORMAL', scopes: ['jobs:read'], settings: { ...settings, ...extra } });
const calls = [];
const actions = Object.fromEntries(['edit', 'suspend', 'resume', 'revoke', 'forget'].map(name => [name, item => calls.push(`${name}:${item.id}`)]));
const labels = status => card(key(status, status === 'REVOKED' ? { revokedAt: 5 } : {}), actions, new Set()).buttons().map(button => button.textContent);

assert.deepEqual(labels('ACTIVE'), ['Edit', 'Suspend', 'Revoke']);
assert.deepEqual(labels('SUSPENDED'), ['Reactivate', 'Edit', 'Revoke']);
assert.deepEqual(labels('EXPIRED'), ['Renew or edit', 'Revoke', 'Delete from archive']);
assert.deepEqual(labels('REVOKED'), ['Delete from archive'], 'A revoked key can never be resumed or edited');
assert.deepEqual(labels('RESERVED'), ['Delete from archive']);
card(key('SUSPENDED'), actions, new Set()).buttons()[0].onclick();
assert.deepEqual(calls, ['resume:SUSPENDED']);
// Names are data: they land in textContent, never parsed as markup.
assert.equal(card(key('ACTIVE'), actions, new Set()).children[0].children[0].textContent, '<b>ACTIVE</b>');

const all = ['REVOKED', 'ACTIVE', 'RESERVED', 'SUSPENDED', 'EXPIRED'].map(status => key(status));
assert.deepEqual(sorted(all).map(item => item.status), ['ACTIVE', 'SUSPENDED', 'EXPIRED', 'REVOKED', 'RESERVED']);
assert.deepEqual(all.filter(item => matches('ARCHIVE', item.status)).map(item => item.status), ['REVOKED', 'RESERVED', 'EXPIRED']);
assert.equal(all.filter(item => matches('ALL', item.status)).length, 5);
assert.ok(Object.keys(statusLabels).every(status => statusLabels[status]));
// Usage chart: 14 bars ending today, accessible summary with totals.
const todayDay = Math.floor(Date.now() / 86400000);
const withUsage = card(key('ACTIVE', { daily: [{ day: todayDay, requests: 3, completionTokens: 120 }, { day: todayDay - 20, requests: 9, completionTokens: 999 }] }), actions, new Set());
const find = (element, className) => element.className === className ? element : element.children?.map(child => find(child, className)).find(Boolean);
const chart = find(withUsage, 'usage-chart');
assert.equal(chart.children.length, 14);
assert.equal(chart.children.at(-1).style.height, '100%');
assert.equal(chart.attributes['aria-label'], 'Last 14 days: 3 requests, 120 output tokens', 'Days older than the window are not counted');
// Accounting days are UTC: the tooltip is the UTC date whatever the browser zone, and the budget line says when it resets.
const { dayLabel, resetText } = await import('../web/admin-keys.js');
assert.equal(dayLabel(20_000), '10/04', 'day 20000 is 2024-10-04 UTC');
const tips = chart.children.map(bar => bar.title);
assert.ok(tips.every(title => title.includes(' UTC: ')), 'tooltips name the UTC day');
assert.ok(/^00:00 UTC \(\d{2}:\d{2} local\)$/.test(resetText()), resetText());
const budgetLine = withUsage.children.find(child => child.className === 'small');
assert.ok(budgetLine.textContent.includes('today (UTC day)') && budgetLine.textContent.includes('resets at 00:00 UTC ('), budgetLine.textContent);
console.log('Admin key checks passed: actions per status, no resume after revocation, filters, ordering, names as text, 14-day usage chart');
