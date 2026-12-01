// A chat keeps its Work project only while the node still lists that project; chats of a deleted project return to Chat.
export async function liveProjectId(client, projectId) {
  if (!projectId) return null;
  const data = await client('/api/projects');
  return (data.projects || []).some(project => project.id === projectId) ? projectId : null;
}
