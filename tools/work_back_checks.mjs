import assert from 'node:assert/strict';
import { backStep } from '../web/work-context.js';

// Android Back inside Work: files, conversation, project page, project list, then Chat. Other pages are not Work's.
const project = { mode: 'work', project: 'p1', conversation: false };
assert.equal(backStep({ mode: 'chat', project: null, conversation: false }, 'chat', false), null, 'Chat mode is not Work');
assert.equal(backStep(project, 'profile', false), null, 'other pages are not Work');
assert.equal(backStep({ mode: 'work', project: null, conversation: false }, 'chat', false), 'chat', 'project list returns to Chat');
assert.equal(backStep(project, 'chat', true), 'files', 'an open files panel closes first');
assert.equal(backStep({ ...project, conversation: true }, 'chat', false), 'project', 'a conversation returns to its project page');
assert.equal(backStep(project, 'chat', false), 'landing', 'a project page returns to the project list');
console.log('Work back checks passed: files, conversation, project page, project list and Chat');
