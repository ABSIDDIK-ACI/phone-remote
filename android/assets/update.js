// New versions of this app, from the project's public releases.
let U = { v: '', notes: [], state: '', percent: 0, err: '', on: true, at: 0 }, upHide = '';
function version() {
  const get = U.state === 'get', run = U.state === 'run', live = get || run;
  $('upbar').hidden = !live && (!U.v || upHide === U.v); $('upgo').hidden = $('uplater').hidden = live;
  $('uptext').textContent = get ? 'Downloading, ' + U.percent + '%' : run ? 'Opening the installer' : U.err && U.v ? U.err : 'Version ' + U.v + ' is ready';
  $('updates').checked = U.on; $('upcheck').textContent = U.state === 'check' ? 'Checking' : U.v ? 'Update to ' + U.v : 'Check now'; $('upcheck').disabled = !!U.state;
  $('ver').textContent = !A.ver ? '' : U.err && !U.v ? U.err : 'You have version ' + A.ver + '.' + (U.v ? ' Version ' + U.v + ' is ready.' : U.at ? ' It is the newest one, checked ' + new Date(U.at).toLocaleString([], { day: 'numeric', month: 'short', hour: 'numeric', minute: '2-digit' }) + '.' : '');
}
const offerUpdate = () => ask('Update to ' + U.v + '?', (U.notes.length ? 'New: ' + U.notes.join(' ') + ' ' : '') + 'Your PCs and settings stay. The first time, Android asks you to allow Phone Remote to install apps.', 'Update', () => { upHide = ''; $('prefs').hidden = true; Phone.update(); }, true);
$('upgo').onclick = offerUpdate; $('uplater').onclick = () => { upHide = U.v; version(); };
$('upcheck').onclick = () => U.v ? offerUpdate() : Phone.checkUpdate(); $('updates').onchange = e => Phone.set('updates', String(e.target.checked));
