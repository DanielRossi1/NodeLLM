// Small DOM helpers for settings that display untrusted document/server names.
export function element(tag, text, className = '') {
  const value = document.createElement(tag); if (text != null) value.textContent = text;
  if (className) value.className = className; return value;
}
export function button(text, action, className = 'secondary') {
  const value = element('button', text, className); value.type = 'button'; value.onclick = action; return value;
}
export function status(root, message) { root.querySelector('[data-library-status]').textContent = message; }
