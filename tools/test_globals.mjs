// Installs test doubles for globals that Node 21+ defines as getter-only (for example navigator).
// Plain assignment to globalThis throws in strict ESM there, so the property is redefined instead.
export function setGlobal(name, value) {
  Object.defineProperty(globalThis, name, { value, configurable: true, writable: true });
}
