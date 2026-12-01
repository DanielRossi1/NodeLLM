"""Long Work-style tasks with automatic checks; prompts are fixed and in Italian like real use."""
import re

CSV_REQUEST = ("Scrivi in JavaScript una funzione parseCSV(text) che restituisca un array di righe (array di stringhe). "
               "Deve gestire campi tra virgolette doppie, virgole dentro le virgolette, virgolette raddoppiate (\"\") e righe vuote da ignorare. "
               "Poi aggiungi dei test che usino solo print() (non console.log) e stampino PASS o FAIL per ciascun caso, almeno 5 casi. "
               "Restituisci tutto il codice in un unico blocco ```javascript.")

BUGGY_FILE = '''// inventory.js — gestione magazzino
function addItem(stock, name, quantity) {
  if (quantity <= 0) throw new Error('quantity must be positive');
  stock[name] = (stock[name] || 0) + quantity;
  return stock;
}
function removeItem(stock, name, quantity) {
  if (!(name in stock)) throw new Error('unknown item ' + name);
  stock[name] = stock[name] - quantity;
  if (stock[name] = 0) delete stock[name];
  return stock;
}
function total(stock) {
  let sum = 0;
  for (const name in stock) sum += name;
  return sum;
}
function lowStock(stock, threshold) {
  return Object.keys(stock).filter(name => stock[name] > threshold).sort();
}
const stock = {};
addItem(stock, 'viti', 10); addItem(stock, 'bulloni', 3); addItem(stock, 'dadi', 7);
removeItem(stock, 'dadi', 7);
print(JSON.stringify(stock), total(stock), JSON.stringify(lowStock(stock, 5)));
'''
FIX_REQUEST = ("Help me develop src/inventory.js in project Magazzino.\nQuesto file ha dei bug: removeItem non elimina gli articoli esauriti "
               "e non controlla le quantità, total restituisce una stringa invece della somma, lowStock restituisce gli articoli sbagliati. "
               "Correggi tutti i bug, aggiungi in removeItem un errore se si toglie più di quanto disponibile, e restituisci il file completo "
               "corretto in un unico blocco ```javascript. L'ultima riga deve stampare il risultato con print().\n\n" + BUGGY_FILE)

MARKDOWN_REQUEST = ("Voglio che mi crei un file .MD con tutto ciò che riesci a trovare sulla trasformata di Fourier: definizione, "
                    "trasformata inversa, proprietà principali, coppie notevoli, DFT e FFT, applicazioni. Usa titoli Markdown e formule LaTeX.")

def code_block(answer):
    blocks = re.findall(r'```[a-zA-Z]*\n([\s\S]*?)```', answer)
    return blocks[-1] if blocks else None

def check_markdown(answer, _run):
    headings = len(re.findall(r'^#{1,3} ', answer, re.M))
    return {'headings': headings, 'formulas': answer.count('$'), 'chars': len(answer),
            'passed': headings >= 4 and answer.count('$') >= 4 and len(answer) >= 1500}

def check_csv(answer, run):
    code = code_block(answer)
    if not code: return {'passed': False, 'reason': 'no code block'}
    output = run(code); text = output.get('result', {}).get('output', '') or output.get('error', '') or ''
    return {'state': output.get('state'), 'output': text[:400], 'pass': text.count('PASS'), 'fail': text.count('FAIL'),
            'passed': output.get('state') == 'COMPLETED' and text.count('PASS') >= 5 and 'FAIL' not in text}

def check_fix(answer, run):
    code = code_block(answer)
    if not code: return {'passed': False, 'reason': 'no code block'}
    output = run(code); text = (output.get('result', {}).get('output', '') or output.get('error', '') or '').strip()
    # Expected after the fixes: {"viti":10,"bulloni":3} 13 ["bulloni"]
    numbers = re.findall(r'\b13\b', text)
    return {'state': output.get('state'), 'output': text[:300], 'passed': output.get('state') == 'COMPLETED'
            and '"dadi"' not in text and bool(numbers) and '["bulloni"]' in text.replace(' ', '')}

TASKS = [('markdown-fourier', MARKDOWN_REQUEST, check_markdown), ('csv-parser', CSV_REQUEST, check_csv), ('fix-inventory', FIX_REQUEST, check_fix)]
