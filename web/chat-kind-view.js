// Composer and banner for the open chat's kind. A text composer never takes an image chat, and an image chat never
// takes a text exchange: the image dock (image model loaded) replaces the composer, and an image chat without an image
// model is read-only.
import { mismatchBanner } from './chat-kind.js';
import { onUserReset } from './api.js';

let imageChatOpen = false;

/** Sign-out or another key: the banner of the previous user's chat is cleared; the next repaint sets it from the new chat. */
onUserReset(() => { imageChatOpen = false; const banner = document.querySelector('#chat-kind-banner'); if (banner) { banner.textContent = ''; banner.hidden = true; } });

/** Paints the banner and composer for the open chat; called on every repaint of the chat. */
export function paintKind({ kind, imageMode }) {
  imageChatOpen = kind === 'image';
  const text = mismatchBanner(kind === 'image' ? 'image' : 'text', imageMode);
  const banner = document.querySelector('#chat-kind-banner');
  if (banner) { banner.textContent = text; banner.hidden = !text; }
  document.querySelector('#composer')?.toggleAttribute?.('hidden', imageMode || imageChatOpen);
}

/** True while an image chat is open; message actions use it to offer only actions that stay in image chats. */
export const isImageChatOpen = () => imageChatOpen;
