import assert from 'node:assert/strict';
import { isEditableElement, keyboardTracker } from '../web/keyboard-viewport.js';

const focused = { editableFocused: true };
const idle = { editableFocused: false };
const reset = { editableFocused: true, reset: true };

// Keyboard opens only when an editable element has focus and the viewport shrank by at least 100 px.
const phone = keyboardTracker();
assert.equal(phone.update(390, 800, idle), false, 'first unfocused measurement sets the baseline');
assert.equal(phone.update(390, 500, focused), true, 'editable focus plus shrink opens the keyboard');
assert.equal(phone.update(390, 800, focused), false, 'keyboard closes when the height returns');

// Shrink without focus is not a keyboard (for example a window resize at unchanged width).
const unfocusedShrink = keyboardTracker();
unfocusedShrink.update(390, 800, idle);
assert.equal(unfocusedShrink.update(390, 500, idle), false, 'shrink without editable focus is ignored');

// Baseline captured while the keyboard is already open (page loaded with focus): no baseline means open while focused.
const loadedWhileOpen = keyboardTracker();
assert.equal(loadedWhileOpen.update(390, 500, focused), true, 'focused start with no baseline keeps the nav hidden');
assert.equal(loadedWhileOpen.update(390, 500, idle), false, 'blur captures the baseline; the nav returns');
assert.equal(loadedWhileOpen.update(390, 800, idle), false, 'full height keeps the nav visible');

// Resize in steps while focused: 790 -> 700 (under threshold) -> 600 (open) -> 790 (closed).
const steps = keyboardTracker();
steps.update(390, 790, idle);
assert.equal(steps.update(390, 790, focused), false, 'focus alone does not open the keyboard');
assert.equal(steps.update(390, 700, focused), false, 'a 90 px step is below the threshold');
assert.equal(steps.update(390, 600, focused), true, 'the step past 100 px opens the keyboard');
assert.equal(steps.update(390, 790, focused), false, 'keyboard closing while still focused restores the nav');

// Threshold boundary: exactly 100 px counts as open, 99 px does not.
const boundary = keyboardTracker();
boundary.update(390, 790, idle);
assert.equal(boundary.update(390, 690, focused), true, 'exactly 100 px is open');
assert.equal(boundary.update(390, 691, focused), false, '99 px is not open');

// Orientation reset while the keyboard is open: the shrunk height must not become the baseline.
const orientation = keyboardTracker();
orientation.update(390, 790, idle);
assert.equal(orientation.update(390, 500, focused), true);
assert.equal(orientation.update(390, 500, reset), true, 'reset with an editable still focused keeps the keyboard open');
assert.equal(orientation.update(390, 500, idle), false, 'blur after reset restores the nav');

// Rotation changes the width: the new width has no baseline; focused it is treated as open, unfocused it recaptures.
const rotated = keyboardTracker();
rotated.update(390, 800, idle);
assert.equal(rotated.update(800, 390, idle), false, 'rotation without focus is not a keyboard');
assert.equal(rotated.update(800, 390, focused), false, 'rotated baseline is the unfocused height');
assert.equal(rotated.update(800, 200, focused), true, 'focused shrink after rotation opens the keyboard');

// Desktop window resize changes the width as well.
const desktop = keyboardTracker();
desktop.update(1200, 900, idle);
assert.equal(desktop.update(800, 500, idle), false, 'window resize without focus is not a keyboard');

// Baseline is the tallest unfocused height: a late closing animation does not lower it.
const late = keyboardTracker();
late.update(390, 800, idle);
late.update(390, 600, idle);
assert.equal(late.update(390, 750, focused), false, 'baseline stays at the tallest height seen');

// Split-screen shrink without focus: one lower measurement is not enough; two consecutive ones re-baseline the viewport,
// so a later focus with no on-screen keyboard is not reported as open.
const oneLower = keyboardTracker();
oneLower.update(400, 800, idle);
oneLower.update(400, 400, idle);
assert.equal(oneLower.update(400, 400, focused), true, 'a single lower unfocused measurement keeps the baseline');
const splitScreen = keyboardTracker();
splitScreen.update(400, 800);
splitScreen.update(400, 400);
splitScreen.update(400, 400);
assert.equal(splitScreen.update(400, 400, focused), false, 'a stable shrink re-baselines; focus with no keyboard is closed');
// The real keyboard after the same width is still open: baseline 800, focused 450.
const keyboard = keyboardTracker();
keyboard.update(400, 800);
assert.equal(keyboard.update(400, 450, focused), true, 'focused shrink below the baseline opens the keyboard');
// A focused measurement is never a re-baseline: the lower height must be measured without focus.
const focusedLow = keyboardTracker();
focusedLow.update(400, 800);
focusedLow.update(400, 400, focused);
focusedLow.update(400, 400, focused);
assert.equal(focusedLow.update(400, 450, focused), true, 'focused measurements never lower the baseline');

// Editable detection covers form controls and contenteditable, and nothing else.
assert.equal(isEditableElement({ tagName: 'TEXTAREA' }), true);
assert.equal(isEditableElement({ tagName: 'INPUT' }), true);
assert.equal(isEditableElement({ tagName: 'SELECT' }), true);
assert.equal(isEditableElement({ tagName: 'DIV', isContentEditable: true }), true);
assert.equal(isEditableElement({ tagName: 'BUTTON' }), false);
assert.equal(isEditableElement({ tagName: 'BODY', isContentEditable: false }), false);
assert.equal(isEditableElement(null), false);

console.log('keyboard viewport checks passed');
