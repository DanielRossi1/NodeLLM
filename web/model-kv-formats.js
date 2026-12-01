// KV cache format list of one model, as returned by POST /api/admin/models/{id}/kv-formats (master only).
const mib = bytes => `${Math.round(bytes / 1048576)} MiB`;
/** Short fit badge for one row; the RAM figures come from the node's estimate, never from this page. */
export function fitBadge(row) {
  if (!row.supported) return 'Unavailable';
  if (row.fitsRam === true) return 'Fits';
  if (row.fitsRam === false) return row.fitsWithLessContext ? `Fits up to ${row.maximumContextTokens} tokens` : 'Does not fit';
  return 'Fit unknown';
}
/** Option text: name, estimated KV size at the requested context, fit badge and the recommendation mark. */
export function optionLabel(row, context) {
  if (!row.supported) return `${row.format} — unavailable: ${row.reason}`;
  const size = Number.isSafeInteger(row.kvBytesCurrent) ? `KV ${mib(row.kvBytesCurrent)} at ${context} tokens` : 'KV size unknown';
  return `${row.format} — ${size} · ${fitBadge(row)}${row.recommended ? ' · Recommended' : ''}`;
}
/**
 * Fills [select] with the formats: unsupported ones stay visible but disabled, with the reason.
 * Keeps the current choice when it is still listed. Returns the warning for a saved format the model refuses, or ''.
 */
export function renderFormats(select, result, stored) {
  const rows = result.formats ?? [], current = select.value || stored;
  select.replaceChildren(...rows.map(row => {
    const option = document.createElement('option');
    option.value = row.format; option.textContent = optionLabel(row, result.context); option.disabled = !row.supported;
    return option;
  }));
  select.value = rows.some(row => row.format === current) ? current : (stored ?? 'F16');
  const saved = rows.find(row => row.format === stored);
  if (!saved || saved.supported) return '';
  const fallback = rows.find(row => row.format === result.recommended);
  return `Saved ${stored} cannot be used with this model: ${saved.reason} ${fallback
    ? `Loading uses ${fallback.format} (recommended) for that load; the saved setting is unchanged until you save.`
    : 'No format is recommended at this context; loading will use F16.'}`;
}
