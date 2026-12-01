"""Cases of the real tool round: setup (own fixtures), prompt, toggles, check and cleanup of what the case created."""
import json

BUGGY = 'def media(valori):\n    totale = 0\n    for v in valori:\n        totale += v\n    return totale / (len(valori) - 1)\n\nprint(media([2, 4, 6]))\n'
CONTRACT = ('Contratto di locazione.\n\nPremessa: le parti concordano quanto segue.\n\n'
            + 'Clausola di riservatezza: le parti non divulgano informazioni sul contratto. ' * 4
            + '\n\nArticolo 3. Il canone mensile è di 850 euro, da pagare entro il giorno 5 di ogni mese con bonifico.\n')
FILLER = 'Parliamo di altro: elenco attività della settimana, riunioni, spesa, palestra e lettura di un libro di storia. '

def used(result, *labels): return any(any(label.lower() in card.lower() for label in labels) for card in result['toolCards'])

def project_setup(api, ev, tag):
    project = api('/api/projects', 'POST', {'title': 'Tool round ' + tag})['id']
    api(f'/api/projects/{project}/files/write', 'POST', {'path': 'calc.py', 'content': BUGGY, 'expectedVersion': 0}); return {'project': project}
def project_check(api, ev, context, result):
    saved = api(f"/api/projects/{context['project']}/files/read", 'POST', {'path': 'calc.py'})
    fixed = saved['version'] >= 2 and '- 1)' not in saved['content'] and 'len(valori)' in saved['content']
    return {'ok': fixed, 'version': saved['version'], 'content': saved['content'][:400], 'editTool': used(result, 'Edit'),
            'fileCard': ev("!!document.querySelector('.message .file-card')")}

def project_cleanup(api, ev, context):
    if context.get('project'): api('/api/projects/' + context['project'], 'DELETE')

def memory_setup(api, ev, tag): return {'project': api('/api/projects', 'POST', {'title': 'Tool round ' + tag})['id']}
def memory_check(api, ev, context, result):
    saved = next((f for f in api(f"/api/projects/{context['project']}")['files'] if f['path'] == 'AGENTS.md'), None)
    text = api(f"/api/projects/{context['project']}/files/read", 'POST', {'path': 'AGENTS.md'})['content'] if saved else ''
    return {'ok': 'ital' in text.lower() and 'standard' in text.lower(), 'memory': text[:600]}

def chat_setup(api, ev, tag):
    messages = [{'type': 'user', 'text': 'Ciao! Ti dico una cosa: il mio gatto si chiama Ciccio ed è arancione.', 'complete': True},
                {'type': 'assistant', 'text': 'Che bel nome! Me lo ricorderò.', 'complete': True}]
    for turn in range(10): messages += [{'type': 'user', 'text': f'{turn}. ' + FILLER * 4, 'complete': True},
                                        {'type': 'assistant', 'text': 'Va bene, ' + FILLER * 3, 'complete': True}]
    title = 'Tool round chat ' + tag; chat = api('/api/chats', 'POST', {'title': title, 'messages': messages})['id']
    return {'chatTitle': title, 'chatId': chat}

def skill_check(api, ev, context, result):
    text = ev("import('/api.js').then(a=>a.request('/api/admin/skills/node/verbale-riunione')).then(r=>r.content||'').catch(()=>'')") or ''
    return {'ok': len(text) > 80, 'skill': text[:600]}
def skill_cleanup(api, ev, context):
    ev("import('/api.js').then(a=>a.request('/api/admin/skills/node/verbale-riunione',{method:'DELETE'})).catch(()=>null)")

def knowledge_setup(api, ev, tag):
    view = ev("Promise.all([import('/api.js'),import('/attachment-upload.js')]).then(([a,u])=>u.upload(a.sessionClient(),new File([%s],'contratto-%s.txt',{type:'text/plain'})))" % (json.dumps(CONTRACT), tag))
    assert view['state'] == 'READY', view
    document = api('/api/knowledge', 'POST', {'attachment': view['id']})
    return {'attachment': view['id'], 'document': document['id']}
def knowledge_cleanup(api, ev, context):
    if context.get('document'): api('/api/knowledge/' + context['document'], 'DELETE')
    if context.get('attachment'): api('/api/attachments/' + context['attachment'], 'DELETE')

MCP_URL = 'https://mcp.deepwiki.com/mcp'
def mcp_setup(api, ev, tag):
    server = api('/api/admin/mcp', 'POST', {'name': 'deepwiki-' + tag, 'url': MCP_URL})
    return {'server': server['id'], 'tools': [t['name'] for t in api(f"/api/admin/mcp/{server['id']}/tools", 'POST', {}).get('tools', [])]}
def mcp_cleanup(api, ev, context):
    if context.get('server'): api('/api/admin/mcp/' + context['server'], 'DELETE')

BLOCKS = """(()=>{const m=[...document.querySelectorAll('.message.assistant')].pop();const blocks=[...m.querySelectorAll('.code-block')];
return {languages:blocks.map(b=>b.dataset.language),kinds:blocks.map(b=>b.dataset.contentKind),katex:m.querySelectorAll('.katex').length,
prose:[...m.querySelectorAll('.answer p')].filter(p=>!p.closest('.code-block')&&p.textContent.trim().length>20).length,copies:m.querySelectorAll('.code-copy').length};})()"""
def blocks_check(api, ev, context, result):
    found = ev(BLOCKS)
    return {'ok': 'python' in found['languages'] and 'json' in found['languages'] and found['katex'] > 0 and found['prose'] > 0
            and found['copies'] == len(found['languages']), 'blocks': found}

def has(selector): return lambda api, ev, context, result: {'ok': ev("!!document.querySelector('.message.assistant:last-of-type %s')" % selector)}
def html_check(api, ev, context, result):
    if not ev("!!document.querySelector('.message.assistant:last-of-type .html-preview')"): return {'ok': False}
    ev("[...document.querySelectorAll('.message.assistant:last-of-type .html-preview button')].find(b=>b.textContent==='Run preview').click()")
    import time; time.sleep(3); frame = ev("!!document.querySelector('.html-preview iframe[sandbox=\"allow-scripts\"]')")
    ev("[...document.querySelectorAll('.html-preview button')].find(b=>b.textContent==='Stop preview')?.click()"); return {'ok': frame, 'framed': frame}

CASES = {
    'edit': {'setup': project_setup, 'check': project_check, 'cleanup': project_cleanup,
             'prompt': 'In calc.py la media di [2, 4, 6] viene sbagliata. Correggi il bug nel file.'},
    'chat_search': {'setup': chat_setup, 'tools': [], 'prompt': 'Come si chiama il mio gatto? Te l\'ho detto all\'inizio di questa conversazione.',
                    'check': lambda api, ev, c, r: {'ok': 'ciccio' in r['answer'].lower(), 'searched': used(r, 'conversation', 'chat')}},
    'skill_create': {'check': skill_check, 'cleanup': skill_cleanup,
                     'prompt': "Crea una skill del nodo chiamata verbale-riunione che spiega come scrivere il verbale di una riunione: partecipanti, decisioni, azioni con responsabile e scadenza."},
    'knowledge': {'setup': knowledge_setup, 'cleanup': knowledge_cleanup, 'tools': [],
                  'prompt': 'Secondo i miei documenti, quanto è il canone mensile del contratto ed entro che giorno si paga?',
                  'check': lambda api, ev, c, r: {'ok': '850' in r['answer'] and '5' in r['answer'], 'searched': used(r, 'librar', 'document')}},
    'research': {'tools': ['deep.research'], 'minutes': 25,
                 'prompt': "Fai una ricerca approfondita: qual è l'ultima versione stabile di Python e quali sono due sue novità principali? Cita le fonti.",
                 'check': lambda api, ev, c, r: {'ok': used(r, 'search', 'fetch', 'web') and ('http' in r['answer'] or 'python.org' in r['answer'].lower()) and 'deadline exceeded' not in r['answer'].lower() and 'failed' not in r['answer'].lower()[-200:]}},
    'memory': {'setup': memory_setup, 'check': memory_check, 'cleanup': project_cleanup,
               'prompt': 'Ricordati per tutto questo progetto: rispondimi sempre in italiano e nei programmi Python usa solo la libreria standard.'},
    'blocks': {'check': blocks_check, 'prompt': "Rispondi così: una frase normale di introduzione; un esempio Python che calcola la media di una lista, "
               "in un blocco di codice; la formula di Eulero come formula matematica; lo stesso sorgente LaTeX in un blocco latex; un piccolo JSON con nome ed età."},
    'chart': {'prompt': 'Fammi un grafico a barre delle vendite trimestrali 2026: Q1 12, Q2 18, Q3 9, Q4 22 (migliaia di euro).', 'check': has('figure.chart')},
    'diagram': {'prompt': "Disegna uno schema del flusso di un ordine online: ordine ricevuto, pagato? se sì spedizione, se no promemoria al cliente.", 'check': has('figure.diagram')},
    'html': {'prompt': 'Scrivi una piccola pagina HTML con un bottone che conta i clic, in un unico blocco html.', 'check': html_check},
    'mcp': {'setup': mcp_setup, 'cleanup': mcp_cleanup, 'tools': ['mcp.call'], 'minutes': 20,
            'prompt': 'Usa gli strumenti MCP disponibili per dirmi in breve di cosa parla il repository GitHub ggml-org/llama.cpp.',
            'check': lambda api, ev, c, r: {'ok': used(r, 'MCP') and 'llama' in r['answer'].lower(), 'serverTools': c.get('tools')}},
}
