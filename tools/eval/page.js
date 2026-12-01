// Installed in the app page by model-eval.py. Uses only the master channel the page already has.
globalThis.__nodellmEval = (() => {
  const channel = import('https://nodellm.local/native.js');
  const json = reply => { const body = JSON.parse(reply.body || 'null'); if (reply.status >= 400) throw new Error(`${reply.status} ${reply.body}`); return body; };
  async function generate(body) {
    const native = await channel, started = performance.now();
    const job = json(await native.request('POST', '/api/jobs', JSON.stringify(body)));
    let first = null, deltas = 0;
    const end = await native.watch(job.id, delta => { deltas++; if (first === null && delta.text) first = performance.now(); });
    const result = json(await native.request('GET', `/api/jobs/${job.id}`));
    return { ...result, end, deltas, firstMs: first && first - started, totalMs: performance.now() - started };
  }
  async function execute(code) {
    const native = await channel;
    let run = json(await native.request('POST', '/api/tools/runs', JSON.stringify({ tool: 'code.execute', arguments: { code } })));
    const id = run.id;
    for (let attempt = 0; attempt < 600 && !['COMPLETED', 'FAILED', 'CANCELLED', 'DENIED', 'EXPIRED'].includes(run.state); attempt++) {
      if (run.state === 'WAITING_APPROVAL') json(await native.request('POST', `/api/admin/tool-approvals/${id}`, JSON.stringify({ allow: true })));
      await new Promise(resolve => setTimeout(resolve, 100));
      run = json(await native.request('GET', `/api/tools/runs/${id}`));
    }
    return run;
  }
  async function complete(body) {
    const native = await channel, started = performance.now();
    const reply = await native.request('POST', '/v1/chat/completions', JSON.stringify(body), 600000);
    return { status: reply.status, body: JSON.parse(reply.body || 'null'), totalMs: performance.now() - started };
  }
  return { generate, execute, complete };
})();
'installed';
