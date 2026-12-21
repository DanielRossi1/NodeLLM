// One card per client key. Built with textContent only: names come from the master but stay data.
import { levelLabels } from './node-settings.js';

export const statusLabels = { ACTIVE: 'Active', SUSPENDED: 'Suspended', EXPIRED: 'Expired', REVOKED: 'Revoked', RESERVED: 'Legacy phone key' };
const order = ['ACTIVE', 'SUSPENDED', 'EXPIRED', 'REVOKED', 'RESERVED'];
const archived = new Set(['EXPIRED', 'REVOKED', 'RESERVED']);
export const matches = (filter, status) => filter === 'ALL' || (filter === 'ARCHIVE' ? archived.has(status) : status === filter);
export const sorted = items => [...items].sort((a, b) => order.indexOf(a.status) - order.indexOf(b.status) || (b.settings.createdAt - a.settings.createdAt));

const date = value => value ? new Date(value).toLocaleString('en', { dateStyle: 'short', timeStyle: 'short' }) : null;
const number = value => Number(value || 0).toLocaleString('en');
const node = (tag, text, className) => { const element = document.createElement(tag); element.textContent = text; if (className) element.className = className; return element; };
const detail = (name, value) => { const row = node('div', '', 'detail-row'); row.append(node('span', name), node('strong', String(value ?? '—'))); return row; };
const today = () => Math.floor(Date.now() / 86400000);
/** Accounting days are UTC days (the same as the Profile activity calendar), so labels are rendered in UTC, never in browser time. */
export const dayLabel = day => new Date(day * 86400000).toLocaleDateString('en', { day: '2-digit', month: '2-digit', timeZone: 'UTC' });
/** "00:00 UTC (HH:MM local)": when the daily budget resets, shown in the viewer's own clock as well. */
export const resetText = () => `00:00 UTC (${new Date(today() * 86400000).toLocaleTimeString('en', { hour: '2-digit', minute: '2-digit', hour12: false })} local)`;

function summary(item) {
  const config = item.settings;
  if (config.disabledReason) return config.disabledReason;
  if (item.status === 'RESERVED') return 'Created for the master by an older version. It can no longer connect and can be deleted.';
  if (item.status === 'REVOKED') return `Revoked on ${date(config.revokedAt)}. It no longer works and cannot be reactivated.`;
  const parts = [config.createdAt ? `Created on ${date(config.createdAt)}` : 'Creation date not recorded',
    config.lastUsedAt ? `last request ${date(config.lastUsedAt)}` : 'never used',
    config.expiresAt ? `${item.status === 'EXPIRED' ? 'expired' : 'expires'} on ${date(config.expiresAt)}` : 'no expiry'];
  return parts.join(' · ');
}

/** Output tokens of the last 14 UTC days as bars; the summary is also the accessible label. */
function usageChart(daily) {
  const days = new Map((daily || []).map(entry => [entry.day, entry])), end = today();
  const series = Array.from({ length: 14 }, (_, index) => days.get(end - 13 + index) || { day: end - 13 + index, requests: 0, completionTokens: 0 });
  const peak = Math.max(1, ...series.map(entry => entry.completionTokens));
  const total = series.reduce((sum, entry) => sum + entry.completionTokens, 0), requests = series.reduce((sum, entry) => sum + entry.requests, 0);
  const chart = node('div', '', 'usage-chart'); chart.setAttribute('role', 'img');
  chart.setAttribute('aria-label', `Last 14 days: ${number(requests)} requests, ${number(total)} output tokens`);
  for (const entry of series) {
    const bar = node('span', '', 'usage-bar'); bar.style.height = `${Math.max(4, Math.round(entry.completionTokens / peak * 100))}%`;
    bar.title = `${dayLabel(entry.day)} UTC: ${number(entry.completionTokens)} token, ${number(entry.requests)} requests`;
    if (!entry.completionTokens) bar.dataset.empty = 'true';
    chart.append(bar);
  }
  const wrap = node('div', '', 'usage-block'); wrap.append(node('p', `Last 14 days: ${number(requests)} requests, ${number(total)} output tokens`, 'small muted'), chart);
  return wrap;
}

/** actions: { edit, suspend, resume, revoke, forget }, each receiving the item. */
export function card(item, actions, open) {
  const config = item.settings;
  const row = node('article', '', 'admin-item key-card');
  const header = node('div', '', 'key-card-header');
  const badge = node('span', statusLabels[item.status] || item.status, 'key-status'); badge.dataset.status = item.status;
  header.append(node("h3", item.name || item.userId), badge); row.append(header, node('p', summary(item), 'small muted'));
  if (!archived.has(item.status) || item.status === 'EXPIRED') {
    const used = config.usageDay === today() ? config.usedTokens : 0;
    row.append(node('p', `Priority ${levelLabels[item.level] || item.level} · ${number(config.maximumTokens)} tokens per request · today (UTC day) ${number(used)} of ${number(config.dailyTokenLimit)}, resets at ${resetText()}`, 'small'));
  }
  const more = node('details'); more.open = open.has(item.id); more.ontoggle = () => more.open ? open.add(item.id) : open.delete(item.id);
  more.append(node('summary', 'Details'), usageChart(config.daily));
  for (const [label, value] of [['Key ID', item.id], ['Permissions', item.scopes.join(', ')], ['Accepted requests', number(config.requestCount)],
    ['Total input tokens', number(config.promptTokens)], ['Total output tokens', number(config.completionTokens)]]) more.append(detail(label, value));
  row.append(more);
  const bar = node('div', '', 'page-actions');
  const button = (label, handler, kind = 'secondary') => { const element = node('button', label, kind); element.type = 'button'; element.onclick = () => handler(item); bar.append(element); };
  if (item.status === 'ACTIVE') { button('Edit', actions.edit); button('Suspend', actions.suspend); }
  if (item.status === 'SUSPENDED') { button('Reactivate', actions.resume, 'primary'); button('Edit', actions.edit); }
  if (item.status === 'EXPIRED') button('Renew or edit', actions.edit);
  if (['ACTIVE', 'SUSPENDED', 'EXPIRED'].includes(item.status)) button('Revoke', actions.revoke, 'secondary danger');
  if (archived.has(item.status)) button('Delete from archive', actions.forget, 'secondary danger');
  row.append(bar);
  return row;
}
