// Common terminal states of jobs and conversation runs; waiting states remain resumable.
const terminal=new Set(['COMPLETED','FAILED','CANCELLED','INTERRUPTED']);
export const isTerminal=state=>terminal.has(state);
