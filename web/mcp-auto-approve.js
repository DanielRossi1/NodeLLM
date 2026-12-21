// "Run without asking" for MCP calls: copy, request shapes and the "Always allow" flow. The node decides; nothing here grants anything.
// Built-in tools that act on the phone or read private data always ask: the node refuses any "run without asking" for them.
// This list only decides what the page offers; the node enforces the rule and reports its own list as `sensitiveTools`.
export const ALWAYS_ASKS_NOTE = 'Always asks: acts on your phone or reads private data.';
export const SERVER_SCOPE_NOTE = 'Does not cover tools that act on your phone or read private data: they always ask.';
export const ALWAYS_ASK_TOOLS = ['camera_capture', 'microphone_transcribe', 'microphone_level', 'sms_draft', 'calendar_add_event', 'alarm_set', 'timer_set', 'alarm_dismiss',
  'calendar_events', 'contacts_search', 'location_last_known'];
// The two names the chat's mcp.call uses for the built-in server (BuiltinTools.answersTo).
const BUILTIN_NAMES = ['builtin', 'Built-in tools'];
const RESERVED = ['resource:read', 'prompt:get'];

// The server a mcp.call names, from the node's listing; the built-in server answers to either of its names.
export function findServer(servers, serverName) {
  return servers.find(server => server.name === serverName || (server.id === 'builtin' && BUILTIN_NAMES.includes(serverName))) ?? null;
}
// The tool an "Always allow" button may mark: a real tool of an MCP call. Reads of resources and prompts are never marked by name.
export function alwaysAllowTarget(name, args = {}) {
  if (name !== 'mcp.call' || typeof args.server !== 'string' || typeof args.tool !== 'string') return null;
  if (!args.tool || RESERVED.includes(args.tool) || alwaysAsks(args.server, args.tool)) return null;
  return { server: args.server, tool: args.tool };
}
// A built-in tool that always asks, by the node's list when it is at hand and by the known names otherwise.
export const alwaysAsks = (serverName, toolName, server = null) =>
  (server ? server.id === 'builtin' : BUILTIN_NAMES.includes(serverName)) && ((server?.sensitiveTools ?? ALWAYS_ASK_TOOLS).includes(toolName) || ALWAYS_ASK_TOOLS.includes(toolName));
export const isSensitive = (server, toolName) => alwaysAsks('', toolName, server);
export const serverPath = server => `/api/admin/mcp/${encodeURIComponent(server.id)}`;
export const toolPath = (server, tool) => `${serverPath(server)}/tools/${encodeURIComponent(tool)}`;

// The confirmation before a switch turns ON. Turning OFF never asks.
export function serverConfirmation(server) {
  return {
    title: `Run every tool of “${server.name}” without asking?`,
    text: `The model can call this server’s tools whenever node policy allows, without asking you each time, in every approval mode of the chat. Node permissions still apply.${server.id === 'builtin' ? ` ${SERVER_SCOPE_NOTE}` : ''}`,
    confirmLabel: 'Run without asking', danger: false,
  };
}
export function toolConfirmation(server, toolName) {
  return {
    title: `Run “${toolName}” without asking?`,
    text: `The model can call this tool whenever node policy allows, without asking you each time, in every approval mode of the chat. Node permissions still apply.`,
    confirmLabel: 'Run without asking', danger: false,
  };
}

// Request bodies: each switch sends only its flag.
export const switchBody = on => JSON.stringify({ autoApprove: on });

// "Always allow" on an approval card: asks first when the tool is sensitive, approves this one call, then marks the tool. The approval
// comes first so a refused approval never leaves a mark behind. Resolves 'saved', 'cancelled' (nothing changed) or throws.
// `client` is the node client, `approve` approves this call once, `confirm` is the app's confirmation dialog.
export async function allowAlways({ client, args, approve, confirm }) {
  const target = alwaysAllowTarget('mcp.call', args);
  if (!target) throw new Error('This call cannot be marked. Allow it once instead.');
  const data = await client('/api/admin/mcp');
  const server = findServer(data.servers, target.server);
  if (!server) throw new Error('The server is no longer listed. Allow it once instead.');
  if (isSensitive(server, target.tool)) throw new Error(ALWAYS_ASKS_NOTE);
  if (!await confirm(toolConfirmation(server, target.tool))) return 'cancelled';
  await approve();
  try { await client(toolPath(server, target.tool), { method: 'PUT', body: switchBody(true) }); }
  catch (error) { throw new Error(`Allowed once. The setting was not saved: ${error.message}`); }
  return 'saved';
}
