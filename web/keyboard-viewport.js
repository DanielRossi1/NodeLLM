// Decides whether the on-screen keyboard is open from visual viewport sizes. Pure: no DOM access.
// The keyboard only opens for an editable element, so it is open when an editable element has focus AND the viewport
// shrank by at least the threshold against the baseline. The baseline is the tallest height seen for the current width
// while no editable element had focus. A lower unfocused height that stays for two consecutive unfocused measurements
// (split-screen, window resize) becomes the new baseline; focused measurements never lower it. A width change or an
// explicit reset starts a new baseline. Focused with no baseline yet (page loaded or rotated while typing) the keyboard
// is assumed open until an unfocused measurement exists.
const KEYBOARD_OPEN_THRESHOLD_PX = 100;
const EDITABLE_TAGS = new Set(['INPUT', 'TEXTAREA', 'SELECT']);

export function isEditableElement(element) {
  if (!element) return false;
  return element.isContentEditable === true || EDITABLE_TAGS.has(element.tagName);
}

export function keyboardTracker() {
  let trackedWidth = null;
  let baseline = null;
  // The unfocused height below the baseline seen so far, with how many consecutive unfocused measurements repeated it.
  let lowered = null;
  return {
    update(width, height, { editableFocused = false, reset = false } = {}) {
      if (reset || width !== trackedWidth) { trackedWidth = width; baseline = null; lowered = null; }
      if (!editableFocused) {
        if (baseline === null || height >= baseline) { baseline = height; lowered = null; }
        else {
          lowered = lowered?.height === height ? { height, count: lowered.count + 1 } : { height, count: 1 };
          if (lowered.count >= 2) { baseline = height; lowered = null; }
        }
        return false;
      }
      lowered = null;
      return baseline === null || baseline - height >= KEYBOARD_OPEN_THRESHOLD_PX;
    },
  };
}
