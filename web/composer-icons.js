// Inline line icons of the composer (currentColor, 24 px grid, decorative: every button carries its own aria-label).
const icon = path => `<svg class="composer-icon" viewBox="0 0 24 24" width="22" height="22" aria-hidden="true" focusable="false" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">${path}</svg>`;
export const icons = Object.freeze({
  attach: icon('<path d="M21 11.5 12.5 20a5.5 5.5 0 0 1-7.8-7.8l9-9a3.7 3.7 0 0 1 5.2 5.2l-9 9a1.8 1.8 0 0 1-2.6-2.6l8.3-8.3"/>'),
  image: icon('<rect x="3.5" y="4.5" width="17" height="15" rx="3"/><circle cx="9" cy="10" r="1.6"/><path d="m4 17 5-4.5 3.5 3 3-2.5 4.5 4"/>'),
  camera: icon('<path d="M4 8.5A2.5 2.5 0 0 1 6.5 6h1.4l1.3-2h5.6l1.3 2h1.4A2.5 2.5 0 0 1 20 8.5v8a2.5 2.5 0 0 1-2.5 2.5h-11A2.5 2.5 0 0 1 4 16.5z"/><circle cx="12" cy="12.5" r="3.3"/>'),
  mic: icon('<rect x="9" y="3" width="6" height="11" rx="3"/><path d="M5.5 11.5a6.5 6.5 0 0 0 13 0M12 18v3"/>'),
  send: icon('<path d="M12 19V5M5.5 11.5 12 5l6.5 6.5"/>'),
  stop: icon('<rect x="6.5" y="6.5" width="11" height="11" rx="2" fill="currentColor"/>'),
  speaker: icon('<path d="M4 9.5h3.5L12 5.5v13l-4.5-4H4zM15.5 9a4 4 0 0 1 0 6M18 6.5a7.5 7.5 0 0 1 0 11"/>'),
  trash: icon('<path d="M4.5 7h15M9.5 7V4.5h5V7M6.5 7l1 12.5h9l1-12.5M10 11v5M14 11v5"/>'),
  check: icon('<path d="m5 12.5 4.5 4.5L19 7.5"/>'),
});
