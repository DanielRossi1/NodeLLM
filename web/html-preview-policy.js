// Policy shared by the live preview and the saved file: the same restrictions, so a saved page cannot reach the network.
export const PREVIEW_CSP = "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; img-src data:; font-src data:; " +
  "connect-src 'none'; frame-src 'none'; worker-src 'none'; object-src 'none'; base-uri 'none'; form-action 'none'";

/** A standalone HTML file for the model's page: the CSP meta comes first so it applies before any model markup. */
export function portableHtml(source) {
  return `<!doctype html>\n<html lang="en"><head><meta charset="utf-8">` +
    `<meta http-equiv="Content-Security-Policy" content="${PREVIEW_CSP}">` +
    `<meta name="viewport" content="width=device-width, initial-scale=1"><title>HTML page</title></head>\n<body>\n${source}\n</body></html>\n`;
}
