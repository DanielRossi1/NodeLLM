// Preset on/off rows: a toggle switch whose id is scoped to the model, so each preset's switches are unique on the page.
import { toggleSwitch } from './toggle-switch.js';

/** Returns the switch row for preset setting [name] of model [modelId]; the switch is `row.querySelector('input')`. */
export function presetToggle(modelId, name, text, checked) {
  return toggleSwitch({ id: `preset-${modelId}-${name}`, label: text, checked });
}
