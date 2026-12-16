// Original outline symbols share one optical size and inherit the navigation color.
const paths = {
  chat: ['M20 11.5a7.5 7.5 0 0 1-7.5 7.5H8l-5 3V11.5A7.5 7.5 0 0 1 10.5 4h2a7.5 7.5 0 0 1 7.5 7.5Z', 'M8 10h7M8 14h4'],
  node: ['M3 12h4l3-8 4 16 3-8h4'],
  models: ['m12 3 9 5-9 5-9-5 9-5Z', 'm3 12 9 5 9-5M3 16l9 5 9-5'],
  admin: ['M5 3v4m0 4v10M12 3v10m0 4v4M19 3v2m0 4v12', 'M2 7h6v4H2zM9 13h6v4H9zM16 5h6v4h-6z'],
  profile: ['M16 7a4 4 0 1 1-8 0 4 4 0 0 1 8 0Z', 'M4 21v-2a6 6 0 0 1 6-6h4a6 6 0 0 1 6 6v2'],
  image: ['M4 5h16v14H4Z', 'M4 16l4.5-4.5 3.5 3.5 2.5-2.5L20 17', 'M15 9.2h.01']
};

/** Decorative by default; a label makes the icon an image for assistive technology (used for chat kinds). */
export function navigationIcon(page, label) {
  if (!Object.hasOwn(paths, page)) throw new Error('Unknown navigation destination');
  const namespace = 'http://www.w3.org/2000/svg';
  const icon = document.createElementNS(namespace, 'svg');
  const attributes = {viewBox:'0 0 24 24',width:'24',height:'24',fill:'none',stroke:'currentColor',
    'stroke-width':'1.8','stroke-linecap':'round','stroke-linejoin':'round',focusable:'false',class:'nav-icon'};
  for (const [name, value] of Object.entries(attributes)) icon.setAttribute(name, value);
  icon.setAttribute('aria-hidden', String(!label));
  for (const definition of paths[page]) {
    const path = document.createElementNS(namespace, 'path');
    path.setAttribute('d', definition); icon.append(path);
  }
  if (label) { icon.setAttribute('role', 'img'); icon.setAttribute('aria-label', label); }
  return icon;
}
