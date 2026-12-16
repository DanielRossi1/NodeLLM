// Image generation settings: size, sampler and step catalogs, and the request the node accepts (ImageGenerationRequest).
export const SIZES = {
  sd1: ['512x512', '512x768', '768x512', '768x768'],
  sdxl: ['1024x1024', '1024x768', '768x1024', '512x512'],
};
export const SAMPLERS = [['euler_a', 'Euler a'], ['euler', 'Euler'], ['heun', 'Heun'], ['dpm++2m', 'DPM++ 2M'], ['dpm++2s_a', 'DPM++ 2S a'], ['lcm', 'LCM']];
export const DEFAULTS = { sd1: { steps: 20, cfg: 7 }, sdxl: { steps: 25, cfg: 5 } };
// JSON numbers are exact only up to 2^53-1, so larger seeds are refused here instead of being rounded silently.
export const MAX_SEED = Number.MAX_SAFE_INTEGER;

/** {request} for a valid form, or {error} with the text to show; the seed is -1 (random) or a whole number from 0. */
export function requestFrom({ prompt, negativePrompt, size, steps, cfgScale, seedText, sampler }) {
  const text = prompt.trim();
  if (!text) return { error: 'Describe the image first.' };
  let seed = -1;
  const seedValue = seedText.trim();
  if (seedValue !== '') {
    seed = Number(seedValue);
    if (!Number.isSafeInteger(seed) || seed < -1 || seed > MAX_SEED) return { error: `Seed must be -1 (random) or a whole number from 0 to ${MAX_SEED}.` };
  }
  const [width, height] = size.split('x').map(Number);
  return { request: { prompt: text, negativePrompt: negativePrompt.trim(), width, height, steps, cfgScale, seed, sampler, scheduler: 'auto' } };
}

/** Family used for defaults and size choices: anything but SDXL is treated as SD1 (the node reports sd1 or sdxl). */
export const familyOf = model => model?.family === 'sdxl' ? 'sdxl' : 'sd1';
/** Identity of the settings a model gets defaults for: null without a model. A name change alone keeps the same key. */
export const modelKey = model => model ? `${model.id}\u0000${familyOf(model)}` : null;
