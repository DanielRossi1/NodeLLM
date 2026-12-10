import assert from 'node:assert/strict';
import { menuPosition } from '../web/menu-place.js';

const view = { viewWidth: 390, viewHeight: 800, width: 190, height: 150 };
// Fits below: stays at the requested point.
assert.deepEqual(menuPosition({ ...view, left: 20, top: 100, flipTop: 90 }), { left: 20, top: 100 });
// Anchor near the bottom: flips so the menu's bottom edge meets the anchor's top edge.
assert.deepEqual(menuPosition({ ...view, left: 20, top: 760, flipTop: 720 }), { left: 20, top: 570 });
// Neither side fits (tiny viewport): stays below and is clamped inside the margin, never off-screen.
const tiny = menuPosition({ viewWidth: 390, viewHeight: 200, width: 190, height: 150, left: 20, top: 150, flipTop: 120 });
assert.equal(tiny.top, 38); assert.ok(tiny.top >= 12);
// Horizontal clamp on both edges.
assert.equal(menuPosition({ ...view, left: 380, top: 100 }).left, 188);
assert.equal(menuPosition({ ...view, left: -40, top: 100 }).left, 12);
// Menu taller than the viewport still starts at the margin.
assert.equal(menuPosition({ ...view, height: 900, left: 20, top: 100 }).top, 12);
// Last item stays reachable: bottom edge never passes viewHeight - margin when it fits above.
const flipped = menuPosition({ ...view, left: 20, top: 790, flipTop: 750 });
assert.ok(flipped.top + 150 <= 800 - 12);
console.log('menu placement checks passed');
