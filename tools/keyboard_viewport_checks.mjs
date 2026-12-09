import assert from 'node:assert/strict';
import { keyboardTracker } from '../web/keyboard-viewport.js';

// Same width, shorter viewport: the keyboard is open; returning to the baseline closes it.
const phone = keyboardTracker(390, 800);
assert.equal(phone.update(390, 500), true, 'keyboard opens at unchanged width');
assert.equal(phone.update(390, 800), false, 'keyboard closes when height returns');

// Rotation changes the width: the new width starts a new baseline, so the nav is not hidden.
const rotated = keyboardTracker(390, 800);
assert.equal(rotated.update(800, 390), false, 'rotation is not a keyboard');

// Desktop window resize changes the width as well.
const desktop = keyboardTracker(1200, 900);
assert.equal(desktop.update(800, 500), false, 'window resize is not a keyboard');

// Orientation change resets the baseline even when the width is unchanged.
const orientation = keyboardTracker(390, 800);
assert.equal(orientation.update(390, 500), true);
assert.equal(orientation.update(390, 500, true), false, 'reset makes the current height the baseline');

// Small shrinks within the 100 px threshold do not count as the keyboard.
const small = keyboardTracker(390, 800);
assert.equal(small.update(390, 750), false, 'shrink under 100 px is ignored');

console.log('keyboard viewport checks passed');
