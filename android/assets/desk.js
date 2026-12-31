// The PC's clipboard, volume, battery, what is playing and its open windows. Also waking it from sleep.
let I = {}, volHold = 0, volT, volNext = null, infoAt = 0, wakeEnds = 0;
const NEWPC = 'Update Phone Remote on the PC to use this.';
const deskOk = () => { if (A.link !== 'connected') toast('Not connected to the PC.'); else if (S.locked === 1) toast('Unlock the PC first.'); else if (!S.desk) toast(NEWPC); else return true; return false; };

// ---- clipboard ----
$('clipup').onclick = () => { Phone.buzz(); if (deskOk()) Phone.clipSend(); };
$('clipdown').onclick = () => { Phone.buzz(); if (deskOk()) send({ t: 'clipget' }); };

// ---- the PC's screen, drawn by the app itself ----
$('see').onclick = () => { Phone.buzz(); if (A.via === 'Internet' && A.link === 'connected') return toast('The screen is shown only near the PC, over Wi-Fi, a hotspot or Bluetooth.'); if (deskOk()) { if (!S.screen) return toast(NEWPC); setAir(false); Phone.screen(); } };

// ---- notifications of the PC ----
let noteBad = '';
function noteState() { $('notes').checked = !!A.notes; $('notehelp').textContent = A.notes && noteBad ? noteBad : 'New notifications from ' + (A.pc || 'the PC') + ' appear on this phone, also with the app closed, while both are on the same Wi-Fi or in Bluetooth range. If they stop, allow background activity for Phone Remote in the phone\'s battery settings.' + (A.hasUnlock ? '' : ' While the PC is locked, they come only when fingerprint unlock is set up.'); }
$('notes').onchange = e => { const on = e.target.checked; noteBad = ''; if (on && A.link === 'connected' && !S.notes) { e.target.checked = false; return toast(NEWPC); } if (on && A.link !== 'connected') { e.target.checked = false; return toast('Not connected to the PC.'); } Phone.set('notes', String(on)); };

// ---- waking ----
function wakeBar() {
  const wait = Date.now() < wakeEnds, show = !!A.paired && A.link === 'offline' && A.why !== 'refused' && !!A.wake;
  $('wakebar').hidden = !show; $('wakego').disabled = wait; $('waketext').textContent = wait ? 'Waking the PC. This can take half a minute.' : 'If the PC is asleep, wake it over this network.';
}
$('wakego').onclick = () => { Phone.buzz(); Phone.wake(); };
function woke(o) { if (!o.ok) return toast('Join the same Wi-Fi as the PC to wake it.'); wakeEnds = Date.now() + 30000; wakeBar(); setTimeout(wakeBar, 30100); }

// ---- volume, battery, what is playing ----
function info(m) {
  I = m; const has = m.vol !== undefined;
  $('deskbox').hidden = !S.desk || !!m.locked; $('volrow').hidden = !has;
  if (has && Date.now() > volHold) { $('vol').value = m.vol; $('volv').textContent = m.mute ? 'Muted' : m.vol + '%'; }
  $('bat').hidden = m.bat === undefined; $('bat').textContent = 'PC battery ' + m.bat + '%' + (m.ac ? ', charging or plugged in' : '');
  $('playing').hidden = !m.play; if (m.play) { $('ptitle').textContent = m.play.n; $('partist').textContent = [m.play.a, m.play.on ? '' : 'Paused'].filter(Boolean).join('. '); }
  $('winopen').textContent = 'Open windows' + (m.wins && m.wins.length ? ', ' + m.wins.length : ''); if (!$('wins').hidden) drawWins();
}
const askInfo = () => { if (A.link === 'connected' && S.desk && S.locked !== 1 && !document.hidden && page === 'media') { infoAt = Date.now(); send({ t: 'info' }); } };
const askSoon = () => setTimeout(askInfo, 350);
setInterval(() => { if (Date.now() - infoAt >= (A.via === 'Internet' ? 9000 : 2900)) askInfo(); }, 500);
const deskState = () => { if (!S.desk || S.locked === 1 || A.link !== 'connected') { $('deskbox').hidden = $('playing').hidden = true; $('wins').hidden = true; I = {}; } wakeBar(); noteState(); };
const volSend = () => { volT = 0; if (volNext !== null) { send({ t: 'vol', x: volNext }); volNext = null; volT = setTimeout(volSend, 120); } };
$('vol').oninput = e => { volHold = Date.now() + 1500; $('volv').textContent = e.target.value + '%'; volNext = +e.target.value; if (!volT) volSend(); };
Q('#p-media [data-k]').forEach(b => b.addEventListener('click', askSoon));

// ---- open windows ----
function drawWins() {
  const l = I.wins || []; $('winnone').hidden = !!l.length;
  $('winlist').replaceChildren(...l.map(w => {
    const r = el('div', '', 'it'), d = el('div'), x = el('button', '✕'); d.append(el('b', w.n), el('small', w.a + (w.min ? '. Minimized' : '')));
    d.onclick = () => { Phone.buzz(); if (send({ t: 'win', x: w.id, k: 'show' })) toast('Opening ' + (w.a || w.n)); askSoon(); };
    x.style.minWidth = '50px'; x.setAttribute('aria-label', 'Close ' + w.n); x.onclick = () => { Phone.buzz(); x.disabled = true; send({ t: 'win', x: w.id, k: 'close' }); setTimeout(askInfo, 700); };
    r.append(d, x); return r;
  }));
}
$('winopen').onclick = () => { $('wins').hidden = false; drawWins(); askInfo(); }; $('winclose').onclick = () => $('wins').hidden = true;
Q('nav button').forEach(b => b.addEventListener('click', () => { $('wins').hidden = true; askInfo(); })); $('who').addEventListener('click', () => $('wins').hidden = true); $('gear').addEventListener('click', () => $('wins').hidden = true);
