import * as api from './api.js';
import { pollTimer } from './poll-backoff.js';
import { confirmAction } from './confirm-dialog.js';
import { allowAlways, alwaysAllowTarget, alwaysAsks, ALWAYS_ASKS_NOTE } from './mcp-auto-approve.js';
const element = (tag,text) => { const node = document.createElement(tag); if (text != null) node.textContent = text; return node; };
export function bind() {
  let active = true, stamp = '';
  const root = document.querySelector('#tool-approval-list'), client = api.sessionClient();
  const poll = pollTimer(() => refresh());
  async function refresh() {
    poll.clear();
    try {
      const result = await client('/api/admin/tool-approvals'); if (!active) return;
      const next = JSON.stringify(result.approvals);
      if (next !== stamp) {
        stamp = next; root.replaceChildren(); root.hidden = result.approvals.length === 0;
        if (result.approvals.length) root.append(element('h3','Pending approvals'));
        for (const request of result.approvals) {
          const row = element('section'); row.className = 'model-entry'; row.append(element('h4',`${request.userId}: ${request.tool}`),element('p',`Client ${request.clientId}`),element('pre',JSON.stringify(request.arguments,null,2)));
          for (const [label,allow] of [['Allow once',true],['Deny',false]]) { const button = element('button',label); button.className = 'secondary'; button.onclick = async () => {
            button.disabled = true;
            try { await client(`/api/admin/tool-approvals/${request.id}`,{method:'POST',body:JSON.stringify({allow})}); if (active) await refresh(); }
            catch(error) { if (active) { row.append(element('p',error.message)); button.disabled = false; } }
          }; row.append(button); }
          if (alwaysAllowTarget(request.tool, request.arguments)) {
            // Approves this call once, then marks the tool; the mark is saved only after the approval succeeds.
            const always = element('button','Always allow'); always.className = 'secondary'; always.onclick = async () => {
              always.disabled = true;
              try {
                const outcome = await allowAlways({ client, args: request.arguments, confirm: confirmAction,
                  approve: () => client(`/api/admin/tool-approvals/${request.id}`,{method:'POST',body:JSON.stringify({allow:true})}) });
                if (active && outcome === 'saved') await refresh(); else always.disabled = false;
              } catch(error) { if (active) { row.append(element('p',error.message)); always.disabled = false; } }
            }; row.append(always);
          }
          else if (request.tool === 'mcp.call' && alwaysAsks(String(request.arguments?.server), String(request.arguments?.tool))) row.append(element('p', ALWAYS_ASKS_NOTE, 'small muted'));
          root.append(row);
        }
      }
    } catch(error) { if (active) { stamp = ''; root.hidden = false; root.textContent = error.message; } } // the error stays visible until a poll succeeds; the next list always repaints
    if (active) poll.arm(2000);
  }
  // A sign-out or key change ends this poll at once: the client it holds belongs to the previous credential.
  const stop = () => { active = false; poll.dispose(); };
  const unregister = api.onUserReset(stop);
  refresh(); return () => { unregister(); stop(); };
}
