const $ = i => document.getElementById(i), Q = s => [...document.querySelectorAll(s)];
let A = {}, S = {}, page = 'pad', toastT, unlocking = false;
const theme = dark => { document.documentElement.dataset.theme = dark ? 'dark' : 'light'; };
const toast = s => { $('toast').textContent = s; $('toast').hidden = false; clearTimeout(toastT); toastT = setTimeout(() => $('toast').hidden = true, 4500); };
const send = o => { const ok = Phone.send(JSON.stringify(o)); if (!ok && o.t !== 'sc') toast('Not connected to the PC.'); return ok; };
const keyOf = k => { const p = k.split('+'); return { t: 'ky', k: p.pop(), m: p }; };
const tapKey = k => { const o = keyOf(k); o.m = [...new Set([...mods(), ...o.m])]; send(o); clearMods(); };
const mods = () => Q('[data-m].sel').map(b => b.dataset.m), clearMods = () => Q('[data-m].sel').forEach(b => b.classList.remove('sel'));

// ---- from the phone ----
const WHY = { pcoff: 'The PC is not nearby and not online. Is it on and awake?', noinet: 'The internet link did not answer. Check the phone\'s internet.', norelay: 'Internet is not set up. Turn it on in Phone Remote on the PC, then connect once nearby.', network: 'PC not found. Is it on and awake?', bt: 'PC not found over Wi-Fi or Bluetooth. Is it on, awake and nearby?', btoff: 'PC not found on this Wi-Fi', btperm: 'PC not found on this Wi-Fi', btpair: 'PC not found on this Wi-Fi', btunknown: 'PC not found. For Bluetooth, turn it on at the PC.', refused: 'This PC no longer knows this phone. Remove it in settings and add it again.', lost: 'Connection lost. Trying again.' };
const BT = { btoff: 'Bluetooth is off on this phone. Turn it on to connect without Wi-Fi.', btperm: 'Allow Bluetooth to connect without Wi-Fi.', btpair: 'Connect with Bluetooth instead. Accept the pairing request on both.' };
const PAIR = { network: 'The PC did not answer. Check the address, or leave it empty to use Bluetooth.', bt: 'Bluetooth could not reach the PC. Check that it is on at the PC, stay nearby and scan again. If it still fails, pair the phone in Windows Bluetooth settings first.', btoff: 'Turn on Bluetooth on this phone, then scan again.', btperm: 'Allow Nearby devices for this app, or join the same Wi-Fi as the PC.', btunknown: 'First pair this phone with the PC in Windows Bluetooth settings, or scan the code instead.', refused: 'That code is wrong or has expired. Choose New code on the PC.', lost: 'The connection dropped. Try again.', notours: 'That is not a Phone Remote code.' };
function on(type, o) {
  if (type === 'app') { A = o; app(); }
  else if (type === 'pc') pc(o);
  else if (type === 'toast') { toast(o.s); unlocking = false; lock(); }
  else if (type === 'unlocking') { unlocking = true; lock(); }
  else if (type === 'unlockEnd') { unlocking = false; lock(); }
  else if (type === 'update') { U = o; version(); }
  else if (type === 'woke') woke(o);
  else if (type === 'moves') { F = o; files(); }
  else if (type === 'answer') { const f = waits.get(o.id); waits.delete(o.id); if (f) f(o); }
  else if (type === 'files') { $('prefs').hidden = true; go('files'); seg('share'); }
  else if (type === 'choose') choose4(o.n);
  else if (type === 'steer') steered(o);
  else if (type === 'edge') { document.documentElement.style.setProperty('--st', o.t + 'px'); document.documentElement.style.setProperty('--sb', o.b + 'px'); }
  else if (type === 'back') { closeGame(); closeEdit(); }
  else if (type === 'vol') slide(o.next);
  else if (type === 'voice') voice(o);
  else if (type === 'pairing') { $('pmsg').textContent = o.s === 'busy' ? 'Connecting' : o.s === 'ok' ? '' : PAIR[o.s]; $('scan').disabled = $('manual').disabled = o.s === 'busy'; if (o.s === 'ok') { adding = false; $('setup').hidden = true; go('pad'); toast('Connected to ' + (A.pc || 'your PC') + '.'); $('code').value = ''; } }
}
let adding = false, slot = '', picking = null;
function pcList(l, tap) { return l.map(p => { const r = el('button', '', 'it'), on = p.slot === A.slot; r.append(line(p.name, on ? $('stat').textContent : ''), el('span', '', 'tick')); r.classList.toggle('sel', on && !picking); r.onclick = () => tap(p); return r; }); }
function app() {
  language(A.ui); $('ui').value = A.ui || 'en'; A.pcs = A.pcs || []; const many = A.pcs.length > 1;
  if (slot !== A.slot) { slot = A.slot; S = {}; unlocking = false; setAir(false); aim(false); changedPC(); }
  $('setup').hidden = A.paired && !adding; $('scancel').hidden = !A.paired; $('name').textContent = A.paired ? A.pc : 'Phone Remote'; $('name').classList.toggle('more', !!A.paired); if (!A.paired) $('pcs').hidden = true;
  if (document.activeElement !== $('label')) $('label').value = A.pc || '';
  $('widp').textContent = 'One tap unlocks the PC when it is locked, and locks it when it is open.' + (many ? ' This adds one for ' + A.pc + '. Each PC can have its own.' : '');
  const up = A.link === 'connected'; gamePage(); if (!up) { closeGame(); S = {}; unlocking = false; setAir(false); } hops();
  $('stat').className = up ? 'on' : ''; $('stat').textContent = up ? 'Connected over ' + A.via : A.why ? WHY[A.why] : A.paired ? 'Connecting' : 'Not connected';
  $('btbar').hidden = up || !BT[A.why]; $('bttext').textContent = BT[A.why] || ''; $('btgo').textContent = A.why === 'btoff' ? 'Turn on' : A.why === 'btperm' ? 'Allow' : 'Use Bluetooth';
  $('mode').value = A.mode; $('guard').checked = A.guard; $('dark').checked = A.dark !== false; theme(A.dark !== false); $('speed').value = A.speed; $('gspeed').value = A.gspeed;
  $('bthelp').textContent = A.bt ? 'Automatic uses whichever of Wi-Fi and Bluetooth can reach the PC first.' : 'The PC has not reported Bluetooth yet. Turn it on there, then scan a new code or connect once.';
  version();
  $('nethelp').textContent = A.net ? 'Internet is ready. Automatic uses it when the PC is not nearby. Unlocking from far away always asks for your fingerprint.' : 'To reach the PC from anywhere, turn on Internet in Phone Remote on the PC, then connect once nearby.';
  $('air').hidden = !A.gyro; if (!A.gyro) { $('aimt').textContent = 'Drag to point'; $('aims').textContent = 'This phone has no gyroscope'; }
  Q('[data-lang]').forEach(b => b.classList.toggle('sel', b.dataset.lang === A.lang)); examples(); lock(); files(); drawPCs(); commands(); deskState();
}
function drawPCs() { if (!$('pcs').hidden && !picking) $('pclist').replaceChildren(...pcList(A.pcs, p => { $('pcs').hidden = true; if (p.slot === A.slot) return; const f = () => Phone.show(p.slot); F.syncing || F.list.some(m => m.state === 'run' || m.state === 'wait') ? ask('Switch to ' + p.name + '?', 'Files are still being copied with ' + A.pc + '. Switching stops that.', 'Switch', f) : f(); })); }
// PCs that stand on one desk with this one: the phone's mouse and keys can go on there.
function hops() {
  const l = A.link === 'connected' && S.pcs || [], e = $('hops'); e.hidden = !l.length || page !== 'pad' && page !== 'keys';
  e.replaceChildren(...l.length ? [{ id: '', n: A.pc || S.pc, on: true }, ...l].map(p => { const b = el('button', p.n); b.classList.toggle('on', p.id === (S.at || '')); b.disabled = !p.on; b.onclick = () => { Phone.buzz(); send({ t: 'hop', s: p.id }); }; return b; }) : []);
}
function pc(m) {
  if (m.t === 'st') { S = m; gamePage(); hops(); if (m.locked === 0) unlocking = false; lock(); files(); deskState(); }
  else if (m.t === 'info') info(m);
  else if (m.t === 'notes') { noteBad = m.s || ''; noteState(); }
  else if (m.t === 'note' || m.t === 'err') { toast(m.s); if (page === 'voice') $('did').textContent = m.s; }
  else if (m.t === 'unlockWait') $('locktext').textContent = 'Press any key on the PC to wake its sign-in screen';
  else if (m.t === 'unlock') { unlocking = false; if (!m.ok) toast(m.s); else Phone.buzz(); lock(); }
}
function lock() {
  $('lockbar').hidden = S.locked !== 1; $('locktext').textContent = unlocking ? 'Unlocking' : S.lockin === false && A.via !== 'Internet' ? 'The PC is locked. The mouse works again after you unlock it.' : 'The PC is locked'; $('unlock').disabled = unlocking;
  $('unlstate').textContent = A.hasUnlock && S.unlock !== false ? A.via === 'Internet' ? 'On. Over the internet, unlocking always asks for your fingerprint.' : 'On. When the PC is locked, tap Unlock and touch the sensor. After that a tap is enough, until the PC has been locked for more than an hour.' : 'Off. To turn it on, open Phone Remote on the PC and choose Set up unlock.';
}
function unlock() { if (S.locked === 0) return toast('The PC is already unlocked.'); Phone.unlock(); }

// ---- navigation ----
const TABS = Q('nav button').map(b => b.dataset.p);
function go(p) { const was = TABS.indexOf(page), now = TABS.indexOf(p); document.body.style.setProperty('--i', now); $('p-' + p).classList.toggle('back', now < was); page = p; hops(); closeGame(); aim(false); if (p !== 'pad') setAir(false); Q('.pg').forEach(e => e.classList.toggle('on', e.id === 'p-' + p)); Q('nav button').forEach(b => b.classList.toggle('on', b.dataset.p === p)); Phone.volumeKeys(p === 'show'); document.activeElement.blur(); }
Q('nav button').forEach(b => b.onclick = () => { if (adding || !A.paired) return; shutPCs(); $('prefs').hidden = true; go(b.dataset.p); });
// ---- several PCs ----
const shutPCs = () => { $('pcs').hidden = true; if (picking) { picking = null; Phone.shareTo(''); } };
function openPCs(title) { setAir(false); $('prefs').hidden = $('sform').hidden = $('pick').hidden = true; $('pcs').hidden = false; $('pcs').querySelector('h2').textContent = title; $('pcadd').hidden = !!picking; $('pcs').querySelector('p').hidden = !!picking; $('pcclose').textContent = picking ? 'Cancel' : 'Done'; }
function choose4(n) { picking = n; openPCs('Send ' + (n === 1 ? 'this' : n + ' files') + ' to'); $('pclist').replaceChildren(...pcList(A.pcs, p => { picking = null; $('pcs').hidden = true; go('files'); seg('share'); Phone.shareTo(p.slot); })); }
$('who').onclick = () => { if (!A.paired || picking || adding) return; if (!$('pcs').hidden) return shutPCs(); openPCs('Your PCs'); drawPCs(); };
$('pcclose').onclick = shutPCs; $('pcadd').onclick = () => { $('pcs').hidden = true; adding = true; $('pmsg').textContent = ''; app(); }; $('scancel').onclick = () => { adding = false; app(); };
$('label').onchange = e => Phone.rename(A.slot, e.target.value);
$('gear').onclick = () => { if (picking || adding) return; $('pcs').hidden = true; setAir(false); if (A.paired) $('prefs').hidden = !$('prefs').hidden; }; $('pclose').onclick = () => $('prefs').hidden = true;
$('lock').onclick = () => S.locked === 1 ? unlock() : send({ t: 'lock' }); $('unlock').onclick = unlock;

// ---- gyro mouse: the phone moves the mouse; touching the pad pauses it so the hand can be moved back ----
let air = false, airT; const HELP = $('padhelp').innerHTML;
function setAir(v) { if (v === air) return; air = v; clearTimeout(airT); Phone.gyro(v); $('air').classList.toggle('sel', v); $('air').setAttribute('aria-pressed', v); $('padhelp').innerHTML = v ? 'Move the phone to move the mouse<br>Tap to click<br>Hold here to pause and move your hand back' : HELP; }
const airPause = () => { if (air) { clearTimeout(airT); Phone.gyro(false); } }, airResume = ms => { if (air) { clearTimeout(airT); airT = setTimeout(() => air && Phone.gyro(true), ms); } };
$('air').onclick = () => { Phone.buzz(); setAir(!air); };

// ---- touchpad ----
let fing = new Map(), t0 = 0, moved = 0, most = 0, lastTap = 0, drag = false, ax = 0, ay = 0, sx = 0, sy = 0, raf = 0;
const flush = () => { raf = 0; const x = Math.trunc(ax), y = Math.trunc(ay); ax -= x; ay -= y; if (x || y) Phone.move(x, y); const v = Math.trunc(sy), h = Math.trunc(sx); if (Math.abs(v) >= 8 || Math.abs(h) >= 8) { sy -= v; sx -= h; send({ t: 'sc', x: h, y: v }); } };
const later = () => { if (!raf) raf = requestAnimationFrame(flush); };
function touchpad(el) {
  el.addEventListener('pointerdown', e => {
    el.setPointerCapture(e.pointerId); airPause(); fing.set(e.pointerId, [e.clientX, e.clientY]);
    if (fing.size === 1) { t0 = e.timeStamp; moved = 0; most = 1; if (e.timeStamp - lastTap < 260) { drag = true; send({ t: 'dn', b: 'l' }); } }
    most = Math.max(most, fing.size);
  });
  el.addEventListener('pointermove', e => {
    const p = fing.get(e.pointerId); if (!p) return;
    const dx = e.clientX - p[0], dy = e.clientY - p[1]; p[0] = e.clientX; p[1] = e.clientY; moved += Math.abs(dx) + Math.abs(dy);
    if (moved < 5) return;
    if (fing.size === 1 && most === 1) { const v = Math.hypot(dx, dy), g = (0.5 + (A.speed || 5) * 0.22) * Math.min(2.6, 0.75 + v * 0.09); ax += dx * g; ay += dy * g; }
    else if (fing.size === 2) { sy += dy * 2.2; sx -= dx * 2.2; }
    later();
  });
  const end = e => {
    if (!fing.delete(e.pointerId) || fing.size) return; airResume(120);
    const tap = moved < 9 && e.timeStamp - t0 < 260 && e.type === 'pointerup';
    if (drag) { send({ t: 'up', b: 'l' }); drag = false; if (tap) send({ t: 'cl', b: 'l' }); lastTap = 0; }
    else if (tap) { Phone.buzz(); if (most === 2) send({ t: 'cl', b: 'r' }); else if (most === 1) { send({ t: 'cl', b: 'l' }); lastTap = e.timeStamp; } }
  };
  el.addEventListener('pointerup', end); el.addEventListener('pointercancel', end);
}
touchpad($('pad'));
{ let y = null; const s = $('strip'); s.onpointerdown = e => { s.setPointerCapture(e.pointerId); y = e.clientY; }; s.onpointermove = e => { if (y === null) return; sy += (e.clientY - y) * 3; y = e.clientY; later(); }; s.onpointerup = s.onpointercancel = () => y = null; }

// ---- buttons ----
Q('[data-hold]').forEach(b => { let d = false; b.onpointerdown = e => { b.setPointerCapture(e.pointerId); d = true; airPause(); airResume(200); Phone.buzz(); send({ t: 'dn', b: b.dataset.hold }); }; b.onpointerup = b.onpointercancel = () => { if (d) { send({ t: 'up', b: b.dataset.hold }); if (page === 'pad') { airPause(); airResume(120); } } d = false; }; });
Q('[data-k]').forEach(b => {
  if (!('rep' in b.dataset)) { b.onclick = () => { Phone.buzz(); tapKey(b.dataset.k); }; return; }
  let t; const stop = () => { clearTimeout(t); clearInterval(t); };
  b.onpointerdown = e => { b.setPointerCapture(e.pointerId); Phone.buzz(); tapKey(b.dataset.k); t = setTimeout(() => t = setInterval(() => tapKey(b.dataset.k), 110), 400); }; b.onpointerup = b.onpointercancel = stop;
});
Q('[data-m]').forEach(b => b.onclick = () => b.classList.toggle('sel'));

// ---- keyboard: send only what changed, so suggestions and corrections work ----
let was = ''; const T = $('type');
T.addEventListener('input', () => {
  const a = [...was], b = [...T.value]; let i = 0; while (i < a.length && i < b.length && a[i] === b[i]) i++;
  const add = b.slice(i).join(''), m = mods();
  if (m.length && add.length === 1 && /[a-z0-9]/i.test(add)) { T.value = was; send({ t: 'ky', k: add.toLowerCase(), m }); clearMods(); return; }
  was = T.value;
  for (let n = a.length - i; n > 0; n--) send({ t: 'ky', k: 'backspace', m: [] });
  if (add) send({ t: 'tx', s: add });
});
T.addEventListener('keydown', e => { if (e.key === 'Enter') { e.preventDefault(); tapKey('enter'); T.value = was = ''; } else if (e.key === 'Backspace' && !T.value) tapKey('backspace'); });
T.addEventListener('blur', () => T.value = was = '');

// ---- presentation ----
let run = 0, base = 0; const secs = () => Math.floor((base + (run ? Date.now() - run : 0)) / 1000);
const clock = () => { const s = secs(), h = Math.floor(s / 3600), m = Math.floor(s / 60) % 60; $('clock').textContent = (h ? h + ':' + String(m).padStart(2, '0') : m) + ':' + String(s % 60).padStart(2, '0'); $('cstart').textContent = run ? 'Pause' : 'Start timer'; };
setInterval(clock, 250); const startClock = () => { if (!run) run = Date.now(); clock(); };
$('cstart').onclick = () => { if (run) { base += Date.now() - run; run = 0; } else run = Date.now(); clock(); }; $('creset').onclick = () => { base = 0; if (run) run = Date.now(); clock(); };
function slide(fwd) { Phone.buzz(); send(keyOf(fwd ? 'pgdn' : 'pgup')); }
$('next').onclick = () => slide(true); $('prevs').onclick = () => slide(false); $('sshow').onclick = () => { if (send(keyOf('f5'))) { base = 0; run = 0; startClock(); } };
let aiming = false, dot = true, last = null; $('dot').onclick = () => { dot = !dot; $('dot').classList.toggle('sel', dot); $('aims').textContent = !A.gyro ? 'This phone has no gyroscope' : dot ? 'Move the phone to move the red dot' : 'Move the phone to move the mouse'; };
function aim(v) { if (v === aiming) return; aiming = v; $('aim').classList.toggle('down', v); if (A.gyro) Phone.gyro(v); if (dot || !v) Phone.send(JSON.stringify({ t: 'laser', ok: v })); if (v) Phone.buzz(); }
$('aim').onpointerdown = e => { $('aim').setPointerCapture(e.pointerId); last = [e.clientX, e.clientY]; aim(true); };
$('aim').onpointermove = e => { if (!aiming || A.gyro) return; ax += (e.clientX - last[0]) * 2; ay += (e.clientY - last[1]) * 2; last = [e.clientX, e.clientY]; later(); };
$('aim').onpointerup = $('aim').onpointercancel = () => aim(false); document.addEventListener('visibilitychange', () => { if (document.hidden) { aim(false); setAir(false); } });

// ---- power ----
let yes; const ask = (t, p, b, f, good) => { $('askyes').classList.toggle('good', !!good); $('askt').textContent = t; $('askp').textContent = p; $('askyes').textContent = b; yes = f; $('ask').hidden = false; };
$('askno').onclick = () => $('ask').hidden = true; $('askyes').onclick = () => { $('ask').hidden = true; yes(); };
let powT; function power(a) {
  if (a === 'lock') return send({ t: 'lock' });
  const L = { sleep: ['Put the PC to sleep?', A.wake ? 'If the PC allows it, Wake PC in this app wakes it again on the same network. Otherwise press a key on the PC.' : 'You will need to press a key on the PC to wake it.', 'Sleep'], restart: ['Restart the PC?', 'Unsaved work may be lost. It restarts after 10 seconds.', 'Restart'], shutdown: ['Shut down the PC?', 'Unsaved work may be lost. It shuts down after 10 seconds.', 'Shut down'] }[a];
  ask(...L, () => { if (send({ t: 'pow', s: a }) && a !== 'sleep') { go('media'); $('cancelpow').hidden = false; clearTimeout(powT); powT = setTimeout(() => $('cancelpow').hidden = true, 10000); } });
}
Q('[data-pow]').forEach(b => b.onclick = () => power(b.dataset.pow)); $('cancelpow').onclick = () => { send({ t: 'pow', s: 'cancel' }); $('cancelpow').hidden = true; };

// ---- voice ----
let live = false; const EX = { 'en-US': ['Unlock', 'Lock', 'Next slide', 'Previous slide', 'Start slideshow', 'Volume up', 'Mute', 'Pause', 'Open Chrome', 'Type good morning', 'Show desktop', 'Take a screenshot', 'Scroll down', 'Shut down'], 'bn-BD': ['আনলক করো', 'লক করো', 'পরের স্লাইড', 'আগের স্লাইড', 'ভলিউম বাড়াও', 'ভলিউম কমাও', 'মিউট', 'গান থামাও', 'ক্রোম খোলো', 'লেখো শুভ সকাল', 'ডেস্কটপ দেখাও', 'স্ক্রিনশট নাও'] };
function examples() { $('ex').replaceChildren(...EX[A.lang].map(s => { const d = document.createElement('div'); d.textContent = s; return d; })); }
const mic = v => { live = v; $('mic').classList.toggle('live', v); };
$('mic').onclick = () => { if (live) { Phone.stopListening(); return; } mic(true); $('heard').textContent = 'Listening'; $('did').textContent = ''; Phone.listen(A.lang); };
Q('[data-lang]').forEach(b => b.onclick = () => Phone.set('lang', b.dataset.lang));
function voice(o) {
  if (o.s === 'partial') $('heard').textContent = o.x; if (o.s === 'error') { mic(false); $('heard').textContent = o.x; }
  if (o.s !== 'final') return; mic(false); const own = ownCommand(o.all); if (own) { $('heard').textContent = own.said; $('did').textContent = own.c.n; return runCommand(own.c); }
  const r = parseVoice(o.all); $('heard').textContent = r ? r.said : o.x;
  if (!r) { $('did').textContent = 'Not a command. Try one from the list below.'; return; }
  $('did').textContent = r.label; const a = r.act; if (a.do === 'unlock') unlock(); else if (a.do === 'power') power(a.a); else (a.list || [a]).forEach(send);
}

// ---- pairing and settings ----
$('scan').onclick = () => Phone.scan();
$('manual').onclick = () => { const h = $('host').value.trim().toUpperCase(), c = $('code').value.toUpperCase().replace(/[^A-Z2-9]/g, ''); if (h && !/^\d{1,3}(\.\d{1,3}){3}$|^([0-9A-F]{2}:){5}[0-9A-F]{2}$/.test(h)) return $('pmsg').textContent = 'Type the address shown on the PC, like 192.168.0.12, or leave it empty for Bluetooth.'; if (c.length !== 20) return $('pmsg').textContent = 'The code has 20 letters and numbers.'; document.activeElement.blur(); Phone.pair(h, c); };
$('btgo').onclick = () => Phone.bluetooth();
$('ui').onchange = e => Phone.set('ui', e.target.value);
$('dark').onchange = e => { theme(e.target.checked); Phone.set('dark', String(e.target.checked)); };
$('mode').onchange = e => Phone.set('mode', e.target.value); $('guard').onchange = e => Phone.set('guard', String(e.target.checked));
for (const k of ['speed', 'gspeed']) $(k).onchange = e => Phone.set(k, e.target.value);
$('widget').onclick = () => { $('widhelp').hidden = false; Phone.addWidget(); };
$('forget').onclick = () => ask('Remove ' + A.pc + '?', 'You will need to scan a new code to connect again. Also remove this phone on the PC.', 'Remove', () => { $('prefs').hidden = true; Phone.forget(A.slot); });
