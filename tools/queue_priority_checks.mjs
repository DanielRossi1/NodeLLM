import assert from 'node:assert/strict';
import { priorityText } from '../web/queue-priority.js';

// The queue shows the level; the raw weight stays as secondary text, with the aging bonus a waiting job has earned.
assert.equal(priorityText({ master: true, priority: 100 }), 'Master');
assert.equal(priorityText({ priority: 100, priorityLevel: 'NORMAL', agingBonus: 0 }), 'Normal · weight 100');
assert.equal(priorityText({ priority: 125, priorityLevel: 'HIGH', agingBonus: 12 }), 'High · weight 125 (aging +12)');
assert.equal(priorityText({ priority: 63, priorityLevel: 'LOW' }), 'Low · weight 63');
// An older node without the level fields: the level is derived from the weight by the same rule.
assert.equal(priorityText({ priority: 63 }), 'Low · weight 63');
assert.equal(priorityText({ priority: 150 }), 'High · weight 150');
assert.equal(priorityText({ priority: 100 }), 'Normal · weight 100');
assert.equal(priorityText({}), '—');
console.log('Queue priority checks passed: level first, weight and aging secondary, master named');
