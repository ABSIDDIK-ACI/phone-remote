// The game pad and the steering wheel. Loaded after app.js.
const BIT = { up: 1, down: 2, left: 4, right: 8, start: 0x10, back: 0x20, l3: 0x40, r3: 0x80, lb: 0x100, rb: 0x200, a: 0x1000, b: 0x2000, x: 0x4000, y: 0x8000 };
const G = { on: '', xbox: false, bits: 0, lt: 0, rt: 0, lx: 0, ly: 0, rx: 0, ry: 0, aim: false, tilt: false };
const clampN = (v, m) => Math.max(-m, Math.min(m, v)), ax16 = v => Math.round(clampN(v, 1) * 32767);
const padOut = () => { if (G.on) Phone.pad([G.bits, Math.round(G.lt * 255), Math.round(G.rt * 255), ax16(G.lx), ax16(G.ly), ax16(G.rx), ax16(G.ry)].join(',')); };
// What each button does. With a real controller the game decides, so the button shows its own name.
const DOES = {
  shoot: { a: 'Jump', b: 'Crouch', x: 'Reload', y: 'Use', lb: 'Switch', rb: 'Throw', l3: 'Sprint', r3: 'Melee', lt: 'Aim', rt: 'Fire', start: 'Menu', back: 'Map', up: '1', right: '2', down: '3', left: '4' },
  drive: { a: 'Hand brake', b: 'Gear +', x: 'Gear −', y: 'Camera', lb: 'Nitro', rb: 'Horn', lt: 'Brake', rt: 'Gas', start: 'Menu', back: 'Reset' }
};
const NAME = { a: 'A', b: 'B', x: 'X', y: 'Y', lb: 'LB', rb: 'RB', l3: 'L3', r3: 'R3', lt: 'LT', rt: 'RT', start: 'Start', back: 'Back', up: '↑', down: '↓', left: '←', right: '→' };

function gamePage() {
  layouts();
  const old = A.link === 'connected' && S.t && !S.pad, x = S.pad === 'x';
  $('gold').hidden = !old; $('gold').textContent = 'Update Phone Remote on the PC to use this.'; Q('[data-game]').forEach(b => b.disabled = old);
  $('gmode').value = A.gmode || 'auto'; $('gkeys').value = A.gkeys || 'wasd'; $('tiltdeg').value = 65 - (A.tiltdeg || 35); $('aspeed').value = A.aspeed || 5; $('aspeed').parentNode.hidden = !A.gyro;
  $('gsee').textContent = x ? 'The PC has the controller driver. Automatic shows games an Xbox controller.' : 'Games see a keyboard and mouse. For an Xbox controller with smooth steering, see Games in Phone Remote on the PC.';
  $('gkeysl').hidden = x && (A.gmode || 'auto') === 'auto';
}
function openGame(k) {
  if (A.link !== 'connected') return toast('Connect to the PC first.');
  if (S.locked === 1) return toast('Unlock the PC first.');
  G.on = k; G.xbox = S.pad === 'x' && (A.gmode || 'auto') === 'auto'; G.bits = G.lt = G.rt = G.lx = G.ly = G.rx = G.ry = 0;
  label(k);
  $('game').hidden = false; $('game').className = k; Phone.game(k, G.xbox); place();
  $('gaim').hidden = !A.gyro; setAimer(false); setTilt(k === 'drive');
}
const label = k => Q('#game [data-g]').forEach(b => { b.textContent = (G.xbox ? NAME : DOES[k])[b.dataset.g] || NAME[b.dataset.g]; b.classList.remove('down'); });
function closeGame() { if (!G.on) return; G.on = ''; $('game').hidden = true; Phone.game('', false); }
function setAimer(v) { if (v && G.tilt) setTilt(false); G.aim = v; $('gaim').classList.toggle('sel', v); $('gaim').setAttribute('aria-pressed', v); Phone.gyroAim(v); }
function setTilt(v) { if (v && G.aim) setAimer(false); G.tilt = v; $('gtilt').classList.toggle('sel', v); $('gtilt').setAttribute('aria-pressed', v); $('gtilt').textContent = G.on === 'shoot' ? 'Tilt to move' : v ? 'Tilt steering on' : 'Tilt steering off'; $('gcenter').textContent = G.on === 'shoot' ? 'Set still' : 'Set straight'; $('game').classList.toggle('tilt', v); $('gcenter').hidden = !v; G.lx = 0; padOut(); Phone.tilt(v); wheel(0); place(); }
const wheel = v => { $('wheel').style.transform = 'rotate(' + Math.round(v * 90) + 'deg)'; };
function steered(o) { if (G.on === 'drive' && G.tilt) wheel(o.v); }

Q('[data-game]').forEach(b => b.onclick = () => openGame(b.dataset.game));
$('gexit').onclick = closeGame; $('gaim').onclick = () => { Phone.buzz(); setAimer(!G.aim); }; $('gtilt').onclick = () => { if (E) { const v = $('game').classList.toggle('tilt'); $('gtilt').textContent = v ? 'With tilt steering' : 'Steering by hand'; E.undo = null; place(); return pickItem(null); } Phone.buzz(); setTilt(!G.tilt); }; $('gcenter').onclick = () => { Phone.buzz(); Phone.center(); };
document.addEventListener('visibilitychange', () => { if (document.hidden) { closeGame(); closeEdit(); } });
for (const k of ['gmode', 'gkeys', 'aspeed']) $(k).onchange = e => Phone.set(k, e.target.value);
$('tiltdeg').onchange = e => Phone.set('tiltdeg', String(65 - e.target.value));

// One finger on one control, whatever the other fingers do.
function hold(el, start, move, end) {
  let id = null;
  el.addEventListener('pointerdown', e => { if (id !== null) return; id = e.pointerId; try { el.setPointerCapture(id); } catch (x) { } e.stopPropagation(); start(e); });
  el.addEventListener('pointermove', e => { if (e.pointerId === id && move) move(e); });
  const stop = e => { if (e.pointerId !== id) return; id = null; end(e); };
  el.addEventListener('pointerup', stop); el.addEventListener('pointercancel', stop);
}
let lookAt = null, ox = 0, oy = 0;
const lookStart = e => lookAt = [e.clientX, e.clientY, e.clientX, e.clientY];
function gaze(e) {
  if (!lookAt) return;
  if (G.xbox) { G.rx = clampN((e.clientX - lookAt[2]) / 60, 1); G.ry = clampN(-(e.clientY - lookAt[3]) / 60, 1); padOut(); return; }
  const g = 0.8 + (A.aspeed || 5) * 0.3; ox += (e.clientX - lookAt[0]) * g; oy += (e.clientY - lookAt[1]) * g; lookAt[0] = e.clientX; lookAt[1] = e.clientY;
  const x = Math.trunc(ox), y = Math.trunc(oy); ox -= x; oy -= y; if (x || y) Phone.move(x, y);
}
const lookEnd = () => { lookAt = null; if (G.rx || G.ry) { G.rx = G.ry = 0; padOut(); } };
Q('#game [data-g]').forEach(b => {
  const g = b.dataset.g, trig = g === 'lt' || g === 'rt';
  const amount = e => { const r = b.getBoundingClientRect(); return G.on === 'drive' ? Math.max(.25, Math.min(1, 1.5 - (e.clientY - r.top) / r.height)) : 1; }; // the upper half of a pedal is full
  const set = v => { if (trig) G[g] = v; else G.bits = v ? G.bits | BIT[g] : G.bits & ~BIT[g]; b.classList.toggle('down', !!v); if (trig) b.style.setProperty('--v', v); padOut(); };
  const aims = g === 'rt' && G; // the firing thumb can keep aiming
  hold(b, e => { Phone.buzz(); set(trig ? amount(e) : 1); if (aims && G.on === 'shoot') lookStart(e); }, e => { if (G.on === 'shoot') { if (aims) gaze(e); } else if (trig) set(amount(e)); }, () => { set(0); if (aims) lookEnd(); });
});
hold($('look'), lookStart, gaze, lookEnd);
{ // the left stick appears under the thumb
  const z = $('stick'), k = $('knob'); let c = null;
  const at = (x, y) => { z.style.setProperty('--x', x + 'px'); z.style.setProperty('--y', y + 'px'); };
  const mv = e => { const r = 52, z1 = r * (+k.parentNode.style.getPropertyValue('--s') || 1), x = (e.clientX - c[0]) / z1, y = (e.clientY - c[1]) / z1, n = Math.max(1, Math.hypot(x, y)); G.lx = x / n; G.ly = -y / n; k.style.transform = `translate(${G.lx * r}px,${-G.ly * r}px)`; padOut(); };
  hold(z, e => { const b = z.getBoundingClientRect(); c = [e.clientX, e.clientY]; at(e.clientX - b.left, e.clientY - b.top); z.classList.add('live'); mv(e); }, mv, () => { G.lx = G.ly = 0; k.style.transform = ''; z.classList.remove('live'); z.style.removeProperty('--x'); z.style.removeProperty('--y'); padOut(); });
}
{ // steering by hand, while tilt steering is off
  let x0 = 0; const s = $('steer'), mv = e => { G.lx = clampN((e.clientX - x0) / (s.clientWidth * .38), 1); wheel(G.lx); padOut(); };
  hold(s, e => { x0 = e.clientX; mv(e); }, mv, () => { G.lx = 0; wheel(0); padOut(); });
}

// ---- place and size of the buttons ----
// Every arrangement (game pad, wheel with tilt, wheel by hand) keeps only what was changed:
// x and y are parts of the screen away from the usual place, s is the size, h is hidden.
let LAY = {}, E = null; // E: the arrangement being edited
const items = () => [...Q('#game [data-g]'), $('stick'), $('steer')];
const itemId = e => e.id || e.dataset.g;
const kindNow = () => $('game').classList.contains('shoot') ? 'shoot' : $('game').classList.contains('tilt') ? 'drive' : 'hand';
function layouts() { if (E) return; try { LAY = JSON.parse(A.layout || '{}') || {}; } catch (e) { LAY = {}; } }
function place() {
  const l = LAY[kindNow()] || {};
  for (const e of items()) {
    const o = l[itemId(e)] || {}, t = e.id === 'stick' ? $('base') : e, put = (n, k, v) => v ? n.style.setProperty(k, v) : n.style.removeProperty(k);
    put(e, '--dx', o.x); put(e, '--dy', o.y); put(t, '--s', o.s); e.classList.toggle('off', !!o.h);
  }
}
function openEdit(k) {
  E = { sel: null, undo: null }; G.xbox = S.pad === 'x' && (A.gmode || 'auto') === 'auto'; label(k); $('game').className = k + ' edit' + (k === 'drive' ? ' tilt' : ''); $('game').hidden = $('gedit').hidden = false; $('gedit').style.left = $('gedit').style.top = '';
  $('gtilt').hidden = false; $('gtilt').classList.remove('sel'); $('gtilt').textContent = 'With tilt steering'; Phone.sideways(true); place(); pickItem(null);
}
function closeEdit() { if (!E) return; pickItem(null); E = null; const j = JSON.stringify(LAY); A.layout = j; Phone.set('layout', j); $('gedit').hidden = $('game').hidden = true; $('game').className = ''; Phone.sideways(false); }
const box = e => (e.id === 'stick' ? $('base') : e).getBoundingClientRect();
const change = f => { const k = kindNow(), id = itemId(E.sel), l = LAY[k] = LAY[k] || {}, o = l[id] = l[id] || {}; f(o); E.undo = null; place(); inside(E.sel, o); pickItem(E.sel); };
// Nothing may leave the screen, or it could not be brought back.
function inside(e, o) {
  const b = box(e), W = innerWidth, H = innerHeight; let x = 0, y = 0;
  if (b.left < 2) x = 2 - b.left; else if (b.right > W - 2) x = W - 2 - b.right;
  if (b.top < 2) y = 2 - b.top; else if (b.bottom > H - 2) y = H - 2 - b.bottom;
  if (x || y) { o.x = (o.x || 0) + x / W; o.y = (o.y || 0) + y / H; place(); }
}
function pickItem(e) {
  E.sel = e; const t = e && (e.id === 'stick' ? $('base') : e); Q('#game .pick').forEach(b => b.classList.remove('pick')); if (t) t.classList.add('pick');
  const o = e && (LAY[kindNow()] || {})[itemId(e)] || {}, s = o.s || 1;
  $('gename').textContent = !e ? 'Drag a button to move it' : (e.id === 'stick' ? 'Move stick' : e.id === 'steer' ? 'Slide to steer' : e.textContent) + ', ' + Math.round(s * 100) + '%';
  $('geless').disabled = !e || s <= .61; $('gemore').disabled = !e || s >= 1.99; $('gehide').disabled = !e; $('gehide').textContent = o.h ? 'Show' : 'Hide'; $('gereset').textContent = E.undo ? 'Undo reset' : 'Reset all';
}
const resize = d => change(o => { o.s = Math.max(.6, Math.min(2, Math.round(((o.s || 1) + d) * 10) / 10)); });
$('geless').onclick = () => resize(-.1); $('gemore').onclick = () => resize(.1); $('gehide').onclick = () => change(o => { o.h = !o.h; });
$('gereset').onclick = () => { const k = kindNow(); if (E.undo) { LAY[k] = E.undo; E.undo = null; } else { E.undo = LAY[k] || {}; delete LAY[k]; } place(); pickItem(null); };
$('gedone').onclick = closeEdit; $('glayout').onclick = () => { $('gwhich').hidden = !$('gwhich').hidden; }; Q('[data-edit]').forEach(b => b.onclick = () => openEdit(b.dataset.edit));
{ // while editing, a finger moves things and nothing is pressed
  let m = null; const g = $('game');
  const down = e => {
    if (!E) return; const t = e.target;
    if (t.id === 'gtilt') { e.stopPropagation(); return; }
    if (t.closest('#gedit')) { if (!t.closest('button')) { const b = $('gedit').getBoundingClientRect(); m = { id: e.pointerId, panel: 1, x: e.clientX - b.left - b.width / 2, y: e.clientY - b.top - b.height / 2 }; } return; }
    e.stopPropagation(); e.preventDefault(); if (m) return;
    const i = t.closest('#base') ? $('stick') : t.closest('[data-g],#steer'); if (!i) return pickItem(null);
    const o = (LAY[kindNow()] || {})[itemId(i)] || {}; pickItem(i); m = { id: e.pointerId, i, px: e.clientX, py: e.clientY, x: o.x || 0, y: o.y || 0, go: false };
  };
  const move = e => {
    if (!E || !m || e.pointerId !== m.id) return; e.stopPropagation();
    if (m.panel) { $('gedit').style.left = Math.max(156, Math.min(innerWidth - 156, e.clientX - m.x)) + 'px'; $('gedit').style.top = Math.max(74, Math.min(innerHeight - 74, e.clientY - m.y)) + 'px'; return; }
    const dx = e.clientX - m.px, dy = e.clientY - m.py; if (!m.go && Math.hypot(dx, dy) < 6) return; m.go = true;
    change(o => { o.x = m.x + Math.round(dx / 4) * 4 / innerWidth; o.y = m.y + Math.round(dy / 4) * 4 / innerHeight; });
  };
  const up = e => { if (m && e.pointerId === m.id) { m = null; } };
  addEventListener('pointerdown', e => { if (E && g.contains(e.target)) down(e); }, true); addEventListener('pointermove', move, true); addEventListener('pointerup', up, true); addEventListener('pointercancel', up, true);
}
