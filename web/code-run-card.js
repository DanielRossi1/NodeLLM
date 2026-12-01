import {section} from './tool-output.js';
// A code-run card always names the language, source, status and both streams; an empty stream says so.
export const NO_OUTPUT='(no output)';
export function statusLine(tool){
  if(tool.timedOut)return 'Stopped: the time limit was reached.';
  if(tool.exitStatus===0)return 'ok (exit 0)';
  return `error (exit ${tool.exitStatus??1})`;
}
/** Sections of a code run with stdout and stderr (new records); older records keep the plain result. */
export function runSections(tool,args={}){
  const source=tool.source||(args.path?`file ${args.path}`:'inline code');
  const lines=[`Language: ${tool.language||'unknown'}`,`Source: ${source}`,`Status: ${statusLine(tool)}`];
  if(tool.exception)lines.push(`Exception: ${tool.exception}`);
  return [section('Run',lines.join('\n')),section('Standard output',tool.stdout||NO_OUTPUT),section('Standard error',tool.stderr||NO_OUTPUT)];
}
