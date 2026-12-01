// Highlighting rules per language. Only comments, strings, numbers and keywords are recognised; other text stays plain.
const words = text => new Set(text.split(' '));
export const languageRules = {
  js: { line: ['//'], block: ['/*', '*/'], quotes: ['"', "'", '`'], keywords: words('break case catch class const continue debugger default delete do else export extends finally for function if import in instanceof let new return super switch this throw try typeof var void while with yield async await of null true false undefined') },
  py: { line: ['#'], triple: ['"""', "'''"], quotes: ['"', "'"], keywords: words('and as assert async await break class continue def del elif else except finally for from global if import in is lambda nonlocal not or pass raise return try while with yield none true false') },
  lua: { line: ['--'], block: ['--[[', ']]'], quotes: ['"', "'"], keywords: words('and break do else elseif end false for function goto if in local nil not or repeat return then true until while') },
  sql: { line: ['--'], block: ['/*', '*/'], quotes: ["'"], keywords: words('select from where insert into values update set delete create table drop alter index join left right inner outer on group by order having limit offset and or not null is as distinct union all case when then else end primary key references default unique like in exists between with returning') },
  css: { block: ['/*', '*/'], quotes: ['"', "'"], keywords: new Set(), properties: true, atRules: true },
  json: { quotes: ['"'], keywords: words('true false null'), properties: true },
};
const extensions = { js: 'js', mjs: 'js', cjs: 'js', jsx: 'js', py: 'py', lua: 'lua', sql: 'sql', css: 'css', json: 'json', md: 'md', markdown: 'md', html: 'html', htm: 'html' };

/** Language name for a project path, or '' when the file type is not highlighted. */
export function languageOf(path) {
  const name = String(path).split('/').pop();
  const dot = name.lastIndexOf('.');
  return dot <= 0 ? '' : extensions[name.slice(dot + 1).toLowerCase()] || '';
}
