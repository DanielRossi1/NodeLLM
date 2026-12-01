// Renders a QR code as SVG: black on white with the 4-module quiet zone in both themes, since scanners expect that contrast.
import { qr } from './qr-matrix.js';
const SVG = 'http://www.w3.org/2000/svg';

/** SVG element for `text`, described by `label` for assistive technology; throws if the text cannot fit a QR code. */
export function qrSvg(text, label) {
  const code = qr(text), side = code.size + 8, svg = document.createElementNS(SVG, 'svg');
  svg.setAttribute('viewBox', `0 0 ${side} ${side}`); svg.setAttribute('class', 'qr-code'); svg.setAttribute('role', 'img'); svg.setAttribute('aria-label', label);
  svg.setAttribute('shape-rendering', 'crispEdges');
  const background = document.createElementNS(SVG, 'rect');
  background.setAttribute('width', side); background.setAttribute('height', side); background.setAttribute('fill', '#ffffff');
  let path = '';
  for (let r = 0; r < code.size; r++) for (let c = 0; c < code.size; c++) if (code.dark(r, c)) path += `M${c + 4} ${r + 4}h1v1h-1z`;
  const modules = document.createElementNS(SVG, 'path'); modules.setAttribute('d', path); modules.setAttribute('fill', '#000000');
  svg.append(background, modules); return svg;
}
