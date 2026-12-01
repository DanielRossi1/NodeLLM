// Rejects with a readable message when a request does not settle in time, so the page can report it and recover.
export function withDeadline(promise, milliseconds, message) {
  let timer;
  const expired = new Promise((_, reject) => { timer = setTimeout(() => reject(new Error(message)), milliseconds); });
  return Promise.race([promise, expired]).finally(() => clearTimeout(timer));
}
