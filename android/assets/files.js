// ---- files: one-off sharing, copying from the PC, folders in sync ----
let F = { list: [], syncs: [] }, tab = 'share', asked = 0; const waits = new Map();
const req = (f, ...a) => new Promise(r => { waits.set(++asked, r); Phone[f](asked, ...a); });
const el = (t, x, c) => { const e = document.createElement(t); if (x) e.textContent = x; if (c) e.className = c; return e; };
const size = n => n < 0 ? '' : n < 1000 ? n + ' B' : n < 1e6 ? Math.round(n / 1e3) + ' KB' : n < 1e9 ? (n / 1e6).toFixed(1) + ' MB' : (n / 1e9).toFixed(2) + ' GB';
const near = () => A.link === 'connected' && A.via !== 'Internet', canCopy = () => near() && S.files === true;
const ICON = { d: '<path d="M3 7a2 2 0 0 1 2-2h4l2 2h8a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2z"/>', f: '<path d="M6 3h8l4 4v14H6zM14 3v4h4"/>', image: '<rect x="3" y="5" width="18" height="14" rx="2"/><path d="M4 17l5-5 4 4 3-3 4 4M15.5 9h.01"/>', video: '<rect x="3" y="5" width="18" height="14" rx="2"/><path d="M10 9l5 3-5 3z"/>', audio: '<path d="M9 18V6l10-2v12"/><circle cx="6.500" cy="18" r="2.500"/><circle cx="16.500" cy="16" r="2.500"/>' };
// What the phone can show by itself, straight from the PC.
const KIND = { image: 'jpg jpeg jfif png gif webp bmp heic heif ico avif', video: 'mp4 m4v mkv webm 3gp mov avi ts mts', audio: 'mp3 m4a aac wav ogg oga opus flac amr mid', pdf: 'pdf', text: 'txt log md csv tsv json xml ini conf yml yaml srt vtt bat ps1 sh py js ts css html htm sql c h cpp java go' };
const kind = n => { const x = (n.match(/\.([^.]+)$/) || [])[1]; return x ? Object.keys(KIND).find(k => KIND[k].split(' ').includes(x.toLowerCase())) : undefined; };
/** The files of the same kind in this folder come along, to go to the next one. */
function view(f) { const k = kind(f.n), all = B.list.filter(x => !x.d && kind(x.n) === k), i = all.indexOf(f), from = Math.max(0, i - 500), l = all.slice(from, i + 500); Phone.look(B.path, JSON.stringify(l.map(x => ({ n: x.n, k, s: x.s }))), i - from); }
const icon = (d, k) => draw(d ? ICON.d : ICON[k] || ICON.f), draw = h => { const s = document.createElementNS('http://www.w3.org/2000/svg', 'svg'); s.setAttribute('viewBox', '0 0 24 24'); s.innerHTML = h; return s; };
const leaf = p => p.replace(/[\\/]+$/, '').split(/[\\/]/).pop() || p;
const line = (a, b, bad) => { const d = el('div'); d.append(el('b', a)); if (b) d.append(el('small', b, bad ? 'bad' : '')); return d; };

function seg(t) { tab = t; if (t === 'browse' && B.list && !B.list.length) B.list = null; Q('.seg button').forEach(b => b.classList.toggle('on', b.dataset.s === t)); Q('.sub').forEach(e => e.classList.toggle('on', e.id === 's-' + t)); files(); }
Q('.seg button').forEach(b => b.onclick = () => seg(b.dataset.s));

let drawn = '';
function files() {
  if (!A.paired) B.list = null;
  const up = A.link === 'connected';
  $('fnote').textContent = !up ? 'Waiting for the PC. Files are copied when it is near.'
    : A.via === 'Internet' ? 'You are connected over the internet. Files are copied only near the PC, over the same Wi-Fi, a hotspot or Bluetooth.'
    : S.t && !S.files ? 'Update Phone Remote on the PC to copy files.'
    : A.via === 'Bluetooth' ? 'Bluetooth is slow for large files. For faster copying, use the same Wi-Fi or connect the PC to this phone\'s hotspot.' : '';
  $('fnote').hidden = !$('fnote').textContent;
  $('fallow').hidden = F.access !== false || tab === 'browse' || tab === 'share' && !F.browse;
  $('fbrowse').checked = !!F.browse; $('bup').disabled = !B.path; $('sadd').disabled = $('snow').disabled = !canCopy(); if (F.syncing) $('snow').disabled = true; $('snow').textContent = F.syncing ? 'Syncing' : 'Sync now';
  if (page === 'files' && tab === 'browse' && canCopy() && !B.list && !B.busy) open('', '');
  const k = JSON.stringify([F.list, F.syncs]); if (k === drawn) return; drawn = k;
  const bad = F.list.filter(m => m.again); $('fredo').hidden = bad.length < 2; $('fredo').textContent = 'Retry all ' + bad.length; $('fredo').onclick = () => bad.slice().reverse().forEach(m => Phone.retryMove(m.id));
  const M = $('moves'); M.replaceChildren(); if (!F.list.length) M.append(el('p', 'Nothing yet.'));
  for (const m of F.list.filter((m, i) => i < 60 || m.again).slice(0, 300)) {
    const r = el('div', '', 'it'), from = m.in ? 'From the PC' : 'To the PC', live = m.state === 'run' || m.state === 'wait';
    const d = line(m.name, m.state === 'wait' ? from + ', waiting' : m.state === 'run' ? from + ', ' + size(m.done) + (m.size > 0 ? ' of ' + size(m.size) : '') : m.state === 'done' ? from + ', ' + size(m.done) : m.state === 'stop' ? 'Stopped' : m.err, m.state === 'fail');
    if (m.state === 'run' && m.size > 0) { const p = el('progress'); p.max = m.size; p.value = m.done; d.append(p); }
    r.append(icon(false), d);
    if (live) { const b = el('button', 'Stop'); b.onclick = () => Phone.stopMove(m.id); r.append(b); } else if (m.again) { const b = el('button', '', 'redo'); b.setAttribute('aria-label', 'Retry ' + m.name); b.append(draw('<path d="M20 11a8 8 0 1 0-2.3 6.3M20 4v7h-7"/>')); b.onclick = () => { Phone.buzz(); b.disabled = true; Phone.retryMove(m.id); }; r.append(b); } else if (m.link) { const b = el('button', 'Open'); b.onclick = () => Phone.openMove(m.link); r.append(b); }
    M.append(r);
  }
  const L = $('slist'); L.replaceChildren(); if (!F.syncs.length) L.append(el('p', 'Choose a folder here and one on the PC. They then fill each other by themselves.')); $('sbat').hidden = !F.syncs.length;
  for (const s of F.syncs) {
    const r = el('div', '', 'it'), way = { both: ' and ', up: ' to ', down: ' from ' }[s.dir];
    const d = line(leaf(s.local) + way + 'PC ' + leaf(s.remote), s.err ? s.err : s.last ? 'Up to date ' + new Date(s.last).toLocaleString([], { dateStyle: 'medium', timeStyle: 'short' }) : 'Not synced yet', s.err);
    const b = el('button', 'Remove'); b.onclick = () => ask('Stop syncing this folder?', 'The files stay where they are, on the phone and on the PC.', 'Stop syncing', () => req('removeSync', s.id)); r.append(icon(true), d, b); L.append(r);
  }
}
$('fsend').onclick = () => Phone.pickFiles(); $('fallow').onclick = () => Phone.allowFiles(); $('snow').onclick = () => Phone.syncNow();
$('fbrowse').onchange = e => { Phone.browse(e.target.checked); if (e.target.checked && !F.access) Phone.allowFiles(); };

// ---- the PC's folders ----
const B = { path: '', up: '', list: null, sel: new Set(), busy: false };
async function open(path, name) {
  const at = A.slot; B.busy = true; const o = await req('folder', true, path, name); B.busy = false; if (at !== A.slot) return files();
  if (o.err) { B.list = B.list || []; if (!B.list.length) $('blist').replaceChildren(el('p', o.err)); else toast(o.err); return; }
  Object.assign(B, { path: o.p || '', up: o.up || '', list: o.e || [] }); B.sel.clear(); $('bpath').textContent = B.path || 'This PC'; $('bup').disabled = !B.path;
  const L = $('blist'); L.replaceChildren(); L.scrollTop = 0; if (!B.list.length) L.append(el('p', 'This folder is empty.'));
  for (const f of B.list) {
    const r = el('button', '', 'it'); r.append(icon(f.d, kind(f.n)), line(f.n, f.d ? '' : size(f.s)));
    if (f.d) { r.onclick = () => f.p ? open(f.p, '') : open(B.path, f.n); L.append(r); continue; }
    const pick = () => { B.sel.has(f.n) ? B.sel.delete(f.n) : B.sel.add(f.n); w.classList.toggle('sel', B.sel.has(f.n)); t.setAttribute('aria-pressed', B.sel.has(f.n)); chosen(); };
    const w = el('div', '', 'file'), t = el('button', '', 'pick'); t.append(el('span', '', 'tick')); t.setAttribute('aria-label', 'Tick ' + f.n); t.setAttribute('aria-pressed', 'false'); t.onclick = pick;
    r.onclick = () => S.peek && kind(f.n) && !B.sel.size ? view(f) : pick(); w.append(r, t); L.append(w);
  }
  chosen(); $('bhint').hidden = !S.peek || !B.list.some(f => !f.d && kind(f.n));
}
const chosen = () => { const n = B.sel.size; $('bcopy').hidden = !n; $('bcopy').textContent = 'Copy ' + (n === 1 ? '1 file' : n + ' files') + ' to phone'; };
$('bup').onclick = () => open(B.up, ''); $('bcopy').onclick = () => { Phone.copy(B.path, JSON.stringify([...B.sel])); seg('share'); open(B.path, ''); };

// ---- choosing a folder on either side ----
const P = { path: '', up: '', pc: false, done: null };
async function look(path, name) {
  const o = await req('folder', P.pc, path, name); if (o.err) return toast(o.err);
  P.path = o.p || ''; P.up = o.up || ''; $('ppath').textContent = P.path || (P.pc ? 'This PC' : 'This phone'); $('pup').disabled = !P.path; $('pyes').disabled = !P.path;
  const l = (o.e || []).filter(f => f.d), L = $('plist'); L.replaceChildren(); L.scrollTop = 0; if (!l.length) L.append(el('p', 'No folders in here.'));
  for (const f of l) { const r = el('button', '', 'it'); r.append(icon(true), line(f.n)); r.onclick = () => f.p ? look(f.p, '') : look(P.path, f.n); L.append(r); }
}
function choose(pc, done) { if (!pc && !F.access) return Phone.allowFiles(); P.pc = pc; P.done = done; $('pickt').textContent = pc ? 'Folder on the PC' : 'Folder on this phone'; $('plist').replaceChildren(); $('ppath').textContent = ''; $('pyes').disabled = true; $('pick').hidden = false; look('', ''); }
$('pup').onclick = () => look(P.up, ''); $('pno').onclick = () => $('pick').hidden = true; $('pyes').onclick = () => { $('pick').hidden = true; P.done(P.path); };
function changedPC() { Object.assign(B, { path: '', up: '', list: null }); B.sel.clear(); $('blist').replaceChildren(); $('bcopy').hidden = $('bhint').hidden = true; two = {}; $('sform').hidden = $('pick').hidden = true; }
let two = {}; const form = () => { $('flocal').textContent = two.l || 'Choose'; $('fremote').textContent = two.r || 'Choose'; $('fstart').disabled = !two.l || !two.r; };
$('sadd').onclick = () => { two = {}; $('ferr').textContent = ''; form(); $('sform').hidden = false; }; $('fcancel').onclick = () => $('sform').hidden = true;
$('flocal').onclick = () => choose(false, p => { two.l = p; form(); }); $('fremote').onclick = () => choose(true, p => { two.r = p; form(); });
$('fstart').onclick = async () => { $('fstart').disabled = true; const o = await req('addSync', two.l, two.r, $('fdir').value); form(); if (o.err) $('ferr').textContent = o.err; else { $('sform').hidden = true; toast('Sync is on.'); } };
Q('nav button').forEach(b => b.addEventListener('click', () => { if (adding) return; $('sform').hidden = $('pick').hidden = true; files(); }));
