import assert from 'node:assert/strict';
import { chatListScope } from '../web/chat-list-scope.js';

// a chat bound to a project that was then deleted must come back to the Chat list.
const chats = [
  { id: 'plain', title: 'Plain chat' },
  { id: 'inProject', title: 'Work chat', projectId: 'p-alive' },
  { id: 'orphan', title: 'Rinomina utils.py', projectId: 'b5392762-82ec-4fb8-9598-fa5879047196' },
];
const projects = { projects: [{ id: 'p-alive' }], unreadable: [] };
assert.deepEqual(chatListScope(chats, projects).map(chat => chat.id), ['plain', 'orphan']);
// Unknown project list (request failed): project chats stay visible rather than vanish.
assert.deepEqual(chatListScope(chats, null).map(chat => chat.id), ['plain', 'inProject', 'orphan']);
// Every chat is returned by exactly one of the two lists: nothing is lost.
const chatList = chatListScope(chats, projects).map(chat => chat.id);
const workList = chats.filter(chat => chat.projectId && projects.projects.some(project => project.id === chat.projectId)).map(chat => chat.id);
assert.deepEqual([...chatList, ...workList].sort(), chats.map(chat => chat.id).sort());
console.log('Chat list scope checks passed: chats of deleted projects return to Chat, live project chats stay in Work');
