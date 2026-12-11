// Shared placement for floating menus: measure the real size, open below the anchor, flip above it when
// the menu would not fit below, and always keep it inside the viewport.
const clamp = (value, low, high) => Math.max(low, Math.min(value, Math.max(low, high)));

/** Pure geometry. [flipTop] is the y a flipped menu's bottom edge sits at (the anchor's top edge). */
export function menuPosition({left, top, flipTop = top, width, height, viewWidth, viewHeight, margin = 12}) {
  const fitsBelow = top + height <= viewHeight - margin, fitsAbove = flipTop - height >= margin;
  const y = fitsBelow || !fitsAbove ? top : flipTop - height;
  return {left: clamp(left, margin, viewWidth - width - margin), top: clamp(y, margin, viewHeight - height - margin)};
}

/** Position a visible fixed-position [menu] at [left],[top]; see menuPosition. The pop-in animation
 *  grows from the requested anchor point, so a flipped menu expands from its bottom edge. */
export function placeMenu(menu, {left, top, flipTop, margin}) {
  const width = menu.offsetWidth, height = menu.offsetHeight;
  const place = menuPosition({left, top, flipTop, width, height, viewWidth: innerWidth, viewHeight: innerHeight, margin});
  menu.style.left = `${place.left}px`; menu.style.top = `${place.top}px`;
  const clamp = (value, low, high) => Math.max(low, Math.min(value, Math.max(low, high)));
  menu.style.transformOrigin = `${clamp(left - place.left, 8, Math.max(8, width - 8))}px ${clamp(top - place.top, 8, Math.max(8, height - 8))}px`;
}
