// Checkbox rows for the preset editor: the visible text is the label's content and is bound with htmlFor, so assistive
// technology announces it. Text is written with textContent only.

/** Checkbox input with an explicit id; [id] must be unique in the page. */
export function checkboxInput(id, checked) {
  const input = document.createElement('input');
  input.type = 'checkbox';
  input.id = id;
  input.checked = checked;
  return input;
}

/** Row that wraps [input] with its [text] as the accessible name, plus the given class. */
export function checkboxRow(input, text, className = 'preset-automatic') {
  const row = document.createElement('label');
  const caption = document.createElement('span');
  row.className = className;
  row.htmlFor = input.id;
  caption.textContent = text;
  row.append(input, caption);
  return row;
}
