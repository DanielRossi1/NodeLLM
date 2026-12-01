/** Chats shown in the Chat list: those without a Work project, and those whose project no longer exists.
 *  A deleted project keeps its chats on the node, so they return to Chat instead of disappearing. Unknown project lists keep them visible. */
export function chatListScope(chats, projects) {
  const known = projects ? new Set((projects.projects || []).map(project => project.id)) : null;
  return chats.filter(chat => !chat.projectId || known === null || !known.has(chat.projectId));
}
