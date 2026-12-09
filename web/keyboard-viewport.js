// Decides whether the on-screen keyboard is open from visual viewport sizes. Pure: no DOM access.
// The keyboard shrinks the viewport height at unchanged width. The baseline is the tallest height seen for the current
// width, so a width change (rotation, window resize) or an explicit reset starts a new baseline instead of hiding the nav.
const KEYBOARD_OPEN_THRESHOLD_PX = 100;

export function keyboardTracker(width, height) {
  let trackedWidth = width;
  let baseline = height;
  return {
    update(nextWidth, nextHeight, reset = false) {
      if (reset || nextWidth !== trackedWidth) { trackedWidth = nextWidth; baseline = nextHeight; }
      else baseline = Math.max(baseline, nextHeight);
      return nextHeight < baseline - KEYBOARD_OPEN_THRESHOLD_PX;
    },
  };
}
