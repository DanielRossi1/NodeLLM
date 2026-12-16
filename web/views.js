import {markup as work} from './work-ui.js';
import { markup as picker } from './tool-controls.js';
export const chat = () => `${work()}<section class="chat-main">
<div id="chat-integrity" hidden></div>
<label id="chat-versions" class="chat-versions" hidden>Chat version<select aria-label="Chat version"></select></label>
<p id="chat-loading" class="small" role="status" hidden>Opening chat…</p>
<div id="chat-scroll" class="chat-scroll" tabindex="0" role="region" aria-label="Conversation"><div class="welcome" id="welcome"><h2>How can I help?</h2><p id="chat-empty-note"></p></div><div class="messages" id="messages" hidden aria-live="polite"></div><button type="button" id="chat-jump" class="chat-jump" hidden aria-label="Jump to latest messages">↓</button></div>
<p id="message-actions-note" class="error small" role="status"></p><dialog id="message-menu" class="message-menu" aria-label="Message actions"></dialog>
<dialog id="message-edit" class="message-edit" aria-labelledby="message-edit-title"><form><h3 id="message-edit-title">Edit message</h3><label class="sr-only" for="edited-message">Message</label><textarea id="edited-message" maxlength="32000" required></textarea><p class="small">The previous version stays in your history.</p><div class="actions"><button type="button" data-edit-cancel>Cancel</button><button class="primary" type="submit">Send edit</button></div></form></dialog>
<dialog id="message-delete" class="message-delete" aria-labelledby="message-delete-title"><h3 id="message-delete-title">Delete this exchange?</h3><p>This deletes the question, the model response and any tool results. Other questions are kept.</p><p class="small">Other chat versions are kept.</p><div class="actions"><button type="button" data-delete-cancel>Cancel</button><button type="button" class="danger" data-delete-confirm>Delete</button></div></dialog>
<div id="chat-preset" class="chat-preset" hidden></div><div id="attachment-draft" class="attachment-draft" hidden></div><p id="attachment-note" class="error small" role="status"></p><p id="chat-kind-banner" class="chat-kind-banner" role="status" hidden></p><form class="composer" id="composer"><button type="button" class="icon-button composer-plus" id="composer-plus" aria-label="Options and tools" aria-expanded="false" aria-controls="composer-menu">＋</button>
<label class="sr-only" for="prompt">Message</label><textarea id="prompt" placeholder="Message NodeLLM…" maxlength="32000" rows="1" required></textarea>
<button class="primary send" type="submit" aria-label="Send message">↑</button><button class="secondary stop" type="button" id="stop-generation" aria-label="Stop response" hidden>■</button>${picker()}</form></section>`;
export { node, models, profile } from './workspace-pages.js';
export { markup as admin } from './administration.js';
export { markup as skills } from './skills-library.js';
