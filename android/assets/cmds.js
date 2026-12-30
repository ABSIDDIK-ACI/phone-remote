// The user's own voice commands and buttons. Kept on the phone, for every PC.
// { n: name, p: [phrases], b: show as a button, a: [steps] }; a step is [kind, value].
let CM = [], cmRaw = null, cmAt = -1, cmEdit = null, cmRun = 0;
const KINDS = { app: 'Open an app', web: 'Open a website', file: 'Open a file or folder', key: 'Press keys', text: 'Type text', wait: 'Wait', power: 'Lock or power' };
const HINT = { app: 'Name, such as Excel', web: 'Address, such as example.com', file: 'Full path, such as D:\\Work\\Sales.xlsx', text: 'Text to type' };
const KEYNAMES = [['enter', 'Enter'], ['esc', 'Esc'], ['tab', 'Tab'], ['space', 'Space'], ['backspace', 'Backspace'], ['delete', 'Delete'], ['up', 'Up'], ['down', 'Down'], ['left', 'Left'], ['right', 'Right'], ['home', 'Home'], ['end', 'End'], ['pgup', 'Page up'], ['pgdn', 'Page down'], ['win', 'Windows key'], ['printscreen', 'Print screen'], ['volup', 'Volume up'], ['voldown', 'Volume down'], ['mute', 'Mute'], ['play', 'Play or pause'], ['next', 'Next track'], ['prev', 'Previous track'], ['plus', 'Plus'], ['minus', 'Minus'],
  ...[...'abcdefghijklmnopqrstuvwxyz0123456789'].map(c => [c, c.toUpperCase()]), ...Array.from({ length: 12 }, (_, i) => ['f' + (i + 1), 'F' + (i + 1)])];
const WAITS = [['1', '1 second'], ['2', '2 seconds'], ['3', '3 seconds'], ['5', '5 seconds'], ['10', '10 seconds']], POWERS = [['lock', 'Lock'], ['sleep', 'Sleep, asks first'], ['restart', 'Restart, asks first'], ['shutdown', 'Shut down, asks first']];
const FIRST = { app: '', web: '', file: '', text: '', key: 'enter', wait: '2', power: 'lock' };

function commands() {
  if (A.cmds === cmRaw) return; cmRaw = A.cmds; try { CM = JSON.parse(cmRaw || '[]'); } catch (e) { CM = []; } if (!Array.isArray(CM)) CM = [];
  const b = CM.filter(c => c.b), say = CM.filter(c => c.p.length);
  $('mybtns').replaceChildren(...b.map(c => { const e = el('button', c.n); e.onclick = () => { Phone.buzz(); runCommand(c); }; return e; })); $('mynone').hidden = !!b.length;
  $('mysay').hidden = !say.length; $('mysay').querySelector('.ex').replaceChildren(...say.map(c => el('div', c.p[0])));
  $('clist').replaceChildren(...CM.map((c, i) => { const r = el('button', '', 'it'), d = el('div'); d.append(el('b', c.n), el('small', [c.p.length ? 'Say: ' + c.p.join(', ') : '', c.b ? 'Button' : ''].filter(Boolean).join('. '))); r.append(d, el('span', 'Change')); r.onclick = () => editCommand(i); return r; }));
}
const ownCommand = all => { for (const s of all) { const n = parseVoice.plain(s), c = n && CM.find(c => c.p.some(p => parseVoice.plain(p) === n)); if (c) return { c, said: s }; } return null; };

// ---- running ----
const site = s => /^https?:\/\//i.test(s) ? s : 'https://' + s;
function stepMsg([k, v]) { return k === 'app' ? { t: 'open', s: v } : k === 'web' ? { t: 'go', s: site(v) } : k === 'file' ? { t: 'go', s: v } : k === 'key' ? keyOf(v) : { t: 'tx', s: v }; }
async function runCommand(c) {
  if (A.link !== 'connected') return toast('Not connected to the PC.');
  if (S.locked === 1) return toast('Unlock the PC first.');
  if (c.a.some(s => s[0] === 'web' || s[0] === 'file') && !S.go) return toast('Update Phone Remote on the PC to open websites and files.');
  const me = ++cmRun, slot = A.slot, pause = ms => new Promise(r => setTimeout(r, ms)); toast(c.n);
  for (let i = 0; i < c.a.length; i++) {
    if (me !== cmRun || slot !== A.slot) return; // another command was started, or another PC was chosen
    const [k, v] = c.a[i];
    if (k === 'wait') { await pause(v * 1000); continue; }
    if (S.locked === 1) return toast('Stopped, because the PC is locked.');
    if (k === 'power') return power(v);
    if (!send(stepMsg(c.a[i]))) return;
    if (i + 1 < c.a.length) await pause(k === 'app' || k === 'web' || k === 'file' ? 1500 : 150); // a window needs time to open
  }
}

// ---- editing ----
const showCmds = v => { $('cmds').hidden = !v; $('cform').hidden = true; if (v) { setAir(false); $('prefs').hidden = $('pcs').hidden = true; } };
Q('.mine').forEach(b => b.onclick = () => CM.length ? showCmds(true) : editCommand(-1)); $('cclose').onclick = () => showCmds(false); $('cadd').onclick = () => editCommand(-1);
Q('nav button, #gear, #who').forEach(b => b.addEventListener('click', () => showCmds(false)));
function editCommand(i) {
  cmAt = i; const c = i < 0 ? { n: '', p: [], b: true, a: [['app', '']] } : CM[i]; cmEdit = c.a.map(s => [...s]); showCmds(false);
  $('ctitle').textContent = i < 0 ? 'New command' : 'Change command'; $('cname').value = c.n; $('csay').value = c.p.join(', '); $('cbtn').checked = c.b; $('cdel').hidden = i < 0; $('cerr').textContent = ''; $('cform').hidden = false; $('cform').scrollTop = 0; steps();
}
const pickList = (l, v, f) => { const s = el('select'); s.append(...l.map(([k, n]) => { const o = el('option', n); o.value = k; return o; })); s.value = v; s.onchange = () => f(s.value); return s; };
function steps() {
  $('csteps').replaceChildren(...cmEdit.map((s, i) => {
    const d = el('div', '', 'step'), top = el('div', '', 'row'), x = el('button', '✕', 'x'); x.setAttribute('aria-label', 'Remove step ' + (i + 1)); x.onclick = () => { cmEdit.splice(i, 1); steps(); };
    const k = pickList(Object.entries(KINDS), s[0], v => { cmEdit[i] = [v, FIRST[v]]; steps(); }); k.setAttribute('aria-label', 'Step ' + (i + 1)); top.append(k, x); d.append(top);
    if (s[0] === 'wait') d.append(pickList(WAITS, s[1], v => s[1] = v)); else if (s[0] === 'power') d.append(pickList(POWERS, s[1], v => s[1] = v));
    else if (s[0] === 'key') {
      const p = s[1].split('+'); let main = p.pop(); const on = new Set(p), put = () => s[1] = [...['ctrl', 'alt', 'shift', 'win'].filter(m => on.has(m)), main].join('+');
      const g = el('div', '', 'grid'); g.append(...['ctrl', 'alt', 'shift', 'win'].map(m => { const b = el('button', m[0].toUpperCase() + m.slice(1), on.has(m) ? 'sel' : ''); b.onclick = () => { on.has(m) ? on.delete(m) : on.add(m); b.classList.toggle('sel', on.has(m)); put(); }; return b; }));
      d.append(g, pickList(KEYNAMES, main, v => { main = v; put(); }));
    } else { const t = el('input'); t.value = s[1]; t.placeholder = HINT[s[0]]; t.maxLength = 500; t.autocapitalize = 'off'; t.autocomplete = 'off'; t.oninput = () => s[1] = t.value; d.append(t); }
    return d;
  }));
  $('cstep').hidden = cmEdit.length >= 20;
}
$('cstep').onclick = () => { cmEdit.push(['app', '']); steps(); };
function readForm() {
  const bad = t => { $('cerr').textContent = t; return null; }, p = [...new Set($('csay').value.split(/[,،;\n]/).map(x => x.trim()).filter(x => parseVoice.plain(x)))], n = $('cname').value.trim() || (p[0] || '').slice(0, 24), b = $('cbtn').checked;
  const a = cmEdit.map(([k, v]) => [k, k === 'text' ? v : v.trim().replace(/^"(.*)"$/, '$1')]);
  if (!n) return bad('Give the command a name.'); if (!b && !p.length) return bad('Type what you will say, or show it as a button.'); if (!a.length) return bad('Add at least one step.');
  const e = a.findIndex(s => !s[1]); if (e >= 0) return bad('Step ' + (e + 1) + ' is empty.');
  for (const [k, v] of a) { if (k === 'web' && !/^(https?:\/\/)?[^\s\/:@]+\.[^\s@]+$|^(https?:\/\/)?localhost\b/i.test(v)) return bad('Check the website address: ' + v); if (k === 'file' && !/^[a-z]:[\\\/]/i.test(v)) return bad('Use the full path, such as D:\\Work\\Sales.xlsx. In Windows, right-click the file and choose Copy as path.'); }
  if (a.slice(0, -1).some(s => s[0] === 'power')) return bad('Lock or power has to be the last step.');
  const twin = p.find(x => CM.some((c, i) => i !== cmAt && c.p.some(y => parseVoice.plain(y) === parseVoice.plain(x)))); if (twin) return bad('Another command already uses "' + twin + '".');
  $('cerr').textContent = ''; return { n, p, b, a };
}
const keep = l => { A.cmds = JSON.stringify(l); Phone.set('cmds', A.cmds); commands(); showCmds(true); };
$('ctest').onclick = () => { const c = readForm(); if (c) runCommand(c); }; $('cno').onclick = () => { $('cform').hidden = true; if (CM.length) showCmds(true); };
$('cok').onclick = () => { const c = readForm(); if (!c) return; const l = [...CM]; if (cmAt < 0) l.push(c); else l[cmAt] = c; document.activeElement.blur(); keep(l); };
$('cdel').onclick = () => ask('Remove "' + CM[cmAt].n + '"?', 'Its button and phrases stop working.', 'Remove', () => keep(CM.filter((_, i) => i !== cmAt)));
Phone.ready(); // last, when every script is loaded
