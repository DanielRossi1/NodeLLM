// File type labels and short glyphs shared by the file list, cards and the viewer.
const kinds = { md: 'Markdown', py: 'Python', js: 'JavaScript', json: 'JSON', txt: 'Text', html: 'HTML', css: 'CSS', csv: 'CSV', sh: 'Shell script', lua: 'Lua', sql: 'SQL' };
export const extension = path => (path.split('/').pop().includes('.') ? path.split('.').pop().toLowerCase() : '');
export const kind = path => kinds[extension(path)] || 'Text file';
export const glyph = path => (extension(path) || 'txt').slice(0, 4).toUpperCase();
