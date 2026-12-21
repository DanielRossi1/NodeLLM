// Policy shared by the live preview and the saved file: the same restrictions, so a saved page cannot reach the network.
export const PREVIEW_CSP = "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; img-src data:; font-src data:; " +
  "connect-src 'none'; frame-src 'none'; worker-src 'none'; object-src 'none'; base-uri 'none'; form-action 'none'";

/** Same guard as the live frame, in the saved file: a click on a link or a form submit cannot leave the page; in-page anchors work.
 *  The CSP has no working navigation directive (navigate-to was dropped from browsers), so this guard and form-action 'none' are
 *  the whole defence. Script in the page itself (location assignment, window.open) is not blockable in a standalone browser. */
export const PORTABLE_GUARD = "document.addEventListener('click',function(e){var a=e.target&&e.target.closest&&e.target.closest('a[href],area[href]');" +
  "if(a&&a.getAttribute('href').charAt(0)!=='#')e.preventDefault()},true);document.addEventListener('submit',function(e){e.preventDefault()},true);";

/** A standalone HTML file for the model's page: the CSP meta comes first so it applies before any model markup. */
export function portableHtml(source) {
  return `<!doctype html>\n<html lang="en"><head><meta charset="utf-8">` +
    `<meta http-equiv="Content-Security-Policy" content="${PREVIEW_CSP}">` +
    `<meta name="viewport" content="width=device-width, initial-scale=1"><script>${PORTABLE_GUARD}</script><title>HTML page</title></head>\n<body>\n${source}\n</body></html>\n`;
}
