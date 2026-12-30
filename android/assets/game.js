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
  Q('#game [data-g]').forEach(b => { b.textContent = (G.xbox ? NAME : DOES[k])[b.dataset.g] || NAME[b.dataset.g]; b.classList.remove('down'); });
  $('game').hidden = false; $('game').className = k; Phone.game(k, G.xbox);
  $('gaim').hidden = !A.gyro; setAimer(false); setTilt(k === 'drive');
}
function closeGame() { if (!G.on) return; G.on = ''; $('game').hidden = true; Phone.game('', false); }
function setAimer(v) { if (v && G.tilt) setTilt(false); G.aim = v; $('gaim').classList.toggle('sel', v); $('gaim').setAttribute('aria-pressed', v); Phone.gyroAim(v); }
function setTilt(v) { if (v && G.aim) setAimer(false); G.tilt = v; $('gtilt').classList.toggle('sel', v); $('gtilt').setAttribute('aria-pressed', v); $('gtilt').textContent = G.on === 'shoot' ? 'Tilt to move' : v ? 'Tilt steering on' : 'Tilt steering off'; $('gcenter').textContent = G.on === 'shoot' ? 'Set still' : 'Set straight'; $('game').classList.toggle('tilt', v); $('gcenter').hidden = !v; G.lx = 0; padOut(); Phone.tilt(v); wheel(0); }
const wheel = v => { $('wheel').style.transform = 'rotate(' + Math.round(v * 90) + 'deg)'; };
function steered(o) { if (G.on === 'drive' && G.tilt) wheel(o.v); }

Q('[data-game]').forEach(b => b.onclick = () => openGame(b.dataset.game));
$('gexit').onclick = closeGame; $('gaim').onclick = () => { Phone.buzz(); setAimer(!G.aim); }; $('gtilt').onclick = () => { Phone.buzz(); setTilt(!G.tilt); }; $('gcenter').onclick = () => { Phone.buzz(); Phone.center(); };
document.addEventListener('visibilitychange', () => { if (document.hidden) closeGame(); });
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
  const mv = e => { const r = 52, x = (e.clientX - c[0]) / r, y = (e.clientY - c[1]) / r, n = Math.max(1, Math.hypot(x, y)); G.lx = x / n; G.ly = -y / n; k.style.transform = `translate(${G.lx * r}px,${-G.ly * r}px)`; padOut(); };
  hold(z, e => { const b = z.getBoundingClientRect(); c = [e.clientX, e.clientY]; at(e.clientX - b.left, e.clientY - b.top); z.classList.add('live'); mv(e); }, mv, () => { G.lx = G.ly = 0; k.style.transform = ''; z.classList.remove('live'); z.style.removeProperty('--x'); z.style.removeProperty('--y'); padOut(); });
}
{ // steering by hand, while tilt steering is off
  let x0 = 0; const s = $('steer'), mv = e => { G.lx = clampN((e.clientX - x0) / (s.clientWidth * .38), 1); wheel(G.lx); padOut(); };
  hold(s, e => { x0 = e.clientX; mv(e); }, mv, () => { G.lx = 0; wheel(0); padOut(); });
}
