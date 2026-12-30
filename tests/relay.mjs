// Runs the real relay in the Workers runtime on this machine, plus a stand-in for Cloudflare's setup calls.
import { createRequire } from 'module'; import fs from 'fs'; import http from 'http';
const { Miniflare } = createRequire('/tmp/mf4/')('miniflare');
const src = process.argv[2];
new Miniflare({ port: 47990, host: '127.0.0.1', modules: [{ type: 'ESModule', path: 'relay.js', contents: fs.readFileSync(src, 'utf8') }], compatibilityDate: '2026-06-01', bindings: { ACCESS: 'testkey' }, durableObjects: { RELAY: { className: 'Relay', useSQLite: true } } }).ready.then(() => console.log('relay ready'));
let sub = '', have = false;
http.createServer((q, r) => { let b = ''; q.on('data', d => b += d).on('end', () => {
  const ok = (result) => r.end(JSON.stringify({ success: true, errors: [], result })), no = (c, m) => { r.statusCode = c; r.end(JSON.stringify({ success: false, errors: [{ code: 1, message: m }], result: null })); };
  fs.appendFileSync('/tmp/cf.log', q.method + ' ' + q.url + '\n' + (b.length < 9000 ? b : '') + '\n');
  if (q.headers.authorization !== 'Bearer good-token-good-token-good') return no(403, 'Authentication error');
  if (q.url === '/accounts') return ok([{ id: 'acc1', name: 'Me' }]);
  if (q.url.endsWith('/workers/subdomain')) { if (q.method === 'PUT') sub = JSON.parse(b).subdomain; return sub ? ok({ subdomain: sub }) : no(404, 'none'); }
  if (q.url.endsWith('/workers/scripts')) return ok(have ? [{ id: have, migration_tag: 'v1' }] : []);
  if (q.method === 'PUT') { const first = b.includes('new_sqlite_classes'); if (first === !!have) return no(412, 'migration tag mismatch'); have = q.url.split('/').pop(); return ok({}); }
  if (q.method === 'POST') return ok({ enabled: true });
  no(404, 'unknown'); }); }).listen(47991, '127.0.0.1');
