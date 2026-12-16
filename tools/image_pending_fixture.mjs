// Transcript stand-in for the image checks: begin and replace store a snapshot per write, as chat.js persists them.
export function fakeChat() {
  const chat = { messages: [], saves: [] };
  const snapshot = () => chat.saves.push(chat.messages.map(message => ({ ...message })));
  chat.record = (type, text, fields = {}) => ({ type, text, ...fields });
  chat.begin = async (prompt, placeholder) => { chat.messages.push(chat.record('user', prompt), placeholder); snapshot(); };
  chat.replace = async (target, replacement = target) => {
    const index = chat.messages.indexOf(target);
    if (index < 0) return false;
    chat.messages[index] = replacement; snapshot(); return true;
  };
  return chat;
}
