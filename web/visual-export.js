// Static copies of a drawn chart or diagram. One layout feeds both the PNG and the SVG so the two files always match.
// Rendering runs only when the user chooses a format; the live figure in the chat is never changed.
const SVG_NS = 'http://www.w3.org/2000/svg';
const STYLE = ['fill', 'fill-opacity', 'stroke', 'stroke-width', 'stroke-opacity', 'stroke-dasharray', 'stroke-linecap', 'stroke-linejoin',
  'opacity', 'font-family', 'font-size', 'font-weight', 'text-anchor', 'dominant-baseline', 'paint-order'];
const PAD = 24, LEGEND_SWATCH = 12, LEGEND_ROW = 24, LEGEND_GAP = 12;
const TITLE = { weight: 600, size: 17, line: 23, lines: 3 }, UNIT = { weight: 400, size: 13, line: 19 }, LEGEND = { weight: 400, size: 13 };
const MAXIMUM_PIXELS = 4096, MINIMUM_SCALE = 2, MAXIMUM_SCALE = 3;

/** Resolve live styles into SVG presentation attributes; inline style attributes are blocked by the page's CSP. */
function inlinePlot(plot) {
  const copy = plot.cloneNode(true), source = [plot, ...plot.querySelectorAll('*')], target = [copy, ...copy.querySelectorAll('*')];
  source.forEach((node, i) => {
    const style = getComputedStyle(node); target[i].removeAttribute('style'); target[i].removeAttribute('tabindex');
    for (const name of STYLE) { const value = style.getPropertyValue(name); if (value) target[i].setAttribute(name, value); }
  });
  const [, , width, height] = (plot.getAttribute('viewBox') || '0 0 640 360').split(/\s+/).map(Number);
  copy.setAttribute('xmlns', SVG_NS); copy.setAttribute('width', width); copy.setAttribute('height', height);
  return { copy, width, height };
}

/** Line breaks by code point (works for any script); the last line is cut with an ellipsis when [maxLines] is exceeded. */
export function wrapText(text, font, maxWidth, maxLines, measure) {
  const lines = []; let line = '';
  for (const character of String(text)) {
    const next = line + character;
    if (line === '' || measure(next, font) <= maxWidth) { line = next; continue; }
    lines.push(line); line = character;
  }
  if (line) lines.push(line);
  if (lines.length <= maxLines) return lines;
  const kept = lines.slice(0, maxLines); let last = kept[maxLines - 1];
  while (last && measure(`${last}…`, font) > maxWidth) last = [...last].slice(0, -1).join('');
  kept[maxLines - 1] = `${last}…`;
  return kept;
}

const measureContext = () => document.createElement('canvas').getContext('2d');
const fontOf = (style, family) => `${style.weight} ${style.size}px ${family}`;

/** Everything a static copy needs, read from the live figure: background, title, unit, plot and legend. */
function compose(figure) {
  const plot = figure.querySelector('svg');
  if (!plot) throw Error('Nothing drawn to export.');
  const style = getComputedStyle(figure), family = style.fontFamily, context = measureContext();
  const measure = (text, font) => { context.font = font; return context.measureText(text).width; };
  const background = style.backgroundColor && style.backgroundColor !== 'rgba(0, 0, 0, 0)' ? style.backgroundColor : getComputedStyle(document.body).backgroundColor;
  const inlined = inlinePlot(plot), items = [];
  const width = inlined.width + PAD * 2; let y = PAD;
  const titleText = figure.querySelector('figcaption')?.textContent || '';
  const unit = figure.getAttribute('data-chart-unit') || '';
  const titleLines = titleText ? wrapText(titleText, fontOf(TITLE, family), inlined.width, TITLE.lines, measure) : [];
  for (const line of titleLines) { items.push({ t: 'text', x: PAD, y, text: line, ...TITLE, family, color: style.color }); y += TITLE.line; }
  if (unit) { items.push({ t: 'text', x: PAD, y, text: `Unit: ${unit}`, ...UNIT, family, color: style.color }); y += UNIT.line; }
  if (titleLines.length || unit) y += 6;
  items.push({ t: 'plot', x: PAD, y, width: inlined.width, height: inlined.height, copy: inlined.copy });
  y += inlined.height;
  const legend = [...figure.querySelectorAll('.chart-legend li')];
  if (legend.length) {
    const column = Math.floor(inlined.width / 3); y += LEGEND_GAP;
    legend.forEach((item, i) => {
      const x = PAD + (i % 3) * column, row = y + Math.floor(i / 3) * LEGEND_ROW, key = item.querySelector('.chart-key');
      const label = wrapText(item.textContent, fontOf(LEGEND, family), column - 24, 1, measure)[0] || '';
      items.push({ t: 'swatch', x, y: row + 2, color: key ? getComputedStyle(key).backgroundColor : style.color });
      items.push({ t: 'text', x: x + 18, y: row, text: label, ...LEGEND, family, color: style.color });
    });
    y += Math.ceil(legend.length / 3) * LEGEND_ROW;
  }
  return { width, height: y + PAD, background, items };
}

const escapeXml = value => String(value).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;').replace(/'/g, '&apos;');
const serialize = node => new XMLSerializer().serializeToString(node);

/** SVG document of the figure: static, vector, text in the app's typeface stack (system fonts), no scripts or external links. */
export function vectorSvg(figure) {
  const frame = compose(figure);
  const parts = [`<svg xmlns="${SVG_NS}" width="${frame.width}" height="${frame.height}" viewBox="0 0 ${frame.width} ${frame.height}">`,
    `<rect width="${frame.width}" height="${frame.height}" fill="${escapeXml(frame.background)}"/>`];
  for (const item of frame.items) {
    if (item.t === 'text') parts.push(`<text x="${item.x}" y="${item.y}" font-family="${escapeXml(item.family)}" font-size="${item.size}" font-weight="${item.weight}" fill="${escapeXml(item.color)}" dominant-baseline="hanging">${escapeXml(item.text)}</text>`);
    else if (item.t === 'swatch') parts.push(`<rect x="${item.x}" y="${item.y}" width="${LEGEND_SWATCH}" height="${LEGEND_SWATCH}" rx="3" fill="${escapeXml(item.color)}"/>`);
    else { item.copy.setAttribute('x', item.x); item.copy.setAttribute('y', item.y); item.copy.setAttribute('width', item.width); item.copy.setAttribute('height', item.height); parts.push(serialize(item.copy)); }
  }
  parts.push('</svg>');
  return new Blob([parts.join('')], { type: 'image/svg+xml' });
}

/** PNG of the figure at device resolution (device pixel ratio, clamped), on the figure's own background. */
export async function pngBlob(figure) {
  const frame = compose(figure), longest = Math.max(frame.width, frame.height);
  const scale = Math.min(Math.max(MINIMUM_SCALE, Math.min(MAXIMUM_SCALE, globalThis.devicePixelRatio || 1)), MAXIMUM_PIXELS / longest);
  const canvas = document.createElement('canvas'); canvas.width = Math.round(frame.width * scale); canvas.height = Math.round(frame.height * scale);
  const context = canvas.getContext('2d'); context.scale(scale, scale);
  context.fillStyle = frame.background; context.fillRect(0, 0, frame.width, frame.height); context.textBaseline = 'top';
  for (const item of frame.items) {
    if (item.t === 'text') { context.font = `${item.weight} ${item.size}px ${item.family}`; context.fillStyle = item.color; context.fillText(item.text, item.x, item.y); }
    else if (item.t === 'swatch') { context.fillStyle = item.color; context.fillRect(item.x, item.y, LEGEND_SWATCH, LEGEND_SWATCH); }
    else await drawPlot(context, item);
  }
  return await new Promise((resolve, reject) => canvas.toBlob(blob => blob ? resolve(blob) : reject(Error('Could not render the image.')), 'image/png'));
}

// A page-made blob: URL (CSP img-src 'self' blob:); data: images stay blocked.
async function drawPlot(context, item) {
  const url = URL.createObjectURL(new Blob([serialize(item.copy)], { type: 'image/svg+xml' })), image = new Image();
  image.src = url;
  try { await image.decode(); context.drawImage(image, item.x, item.y, item.width, item.height); } finally { URL.revokeObjectURL(url); }
}
