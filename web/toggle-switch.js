// Toggle switch: the one on/off control of the settings pages. The row reads label left, switch right. The switch is a
// real checkbox with role=switch, so Space, focus and the checked state behave as for a checkbox; CSS draws the track.

import { element } from './settings-ui.js';

/**
 * Returns the row element (a label): [label][switch]. `label` is text or a node with rich content; an empty label leaves
 * only the switch. Use `row.querySelector('input')` for the switch itself. `id` is set on the switch when given.
 * `ariaLabel` names the switch for assistive technology; it defaults to a text label and is required for a node label.
 * `onChange(checked)` runs after each user change; the switch keeps the state the caller sets afterwards.
 */
export function toggleSwitch({ id = '', label = '', checked = false, disabled = false, ariaLabel = typeof label === 'string' ? label : '', onChange }) {
  const row = element('label', null, disabled ? 'toggle-row is-disabled' : 'toggle-row');
  const input = element('input');
  input.type = 'checkbox';
  if (id) input.id = id;
  input.setAttribute('role', 'switch');
  if (ariaLabel) input.setAttribute('aria-label', ariaLabel);
  input.checked = checked;
  input.disabled = disabled;
  input.onchange = () => onChange?.(input.checked);
  const text = element('span', null, 'toggle-text');
  if (typeof label === 'string') text.textContent = label; else text.append(label);
  row.append(text, input);
  return row;
}
