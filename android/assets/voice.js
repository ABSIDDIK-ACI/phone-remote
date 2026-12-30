// Turns a spoken sentence into one action. English and Bangla.
(function (root) {
  const N = s => s.normalize('NFC').toLowerCase().replace(/[^\p{L}\p{N}\p{M}\s'+]/gu, ' ').replace(/\s+/g, ' ').trim();
  const key = (k, m) => ({ t: 'ky', k, m: m || [] });
  const rep = (a, n) => ({ list: Array(n).fill(a) });
  const R = [
    [/^(unlock|open)( (the|my))? (pc|computer|laptop|screen|desktop)$|^unlock$|আনলক|লক খো/, () => ({ do: 'unlock' }), 'Unlock'],
    [/^lock( (the|my))?( (pc|computer|laptop|screen|desktop))?$|^(পিসি |কম্পিউটার |স্ক্রিন )?লক( কর.*)?$/, () => ({ t: 'lock' }), 'Lock'],
    [/^(shut ?down|turn off|power off|switch off)( (the|my))?( (pc|computer|laptop))?$|শাট ?ডাউন|(পিসি|কম্পিউটার) বন্ধ/, () => ({ do: 'power', a: 'shutdown' }), 'Shut down'],
    [/^(restart|reboot)( (the|my))?( (pc|computer|laptop))?$|রিস্টার্ট/, () => ({ do: 'power', a: 'restart' }), 'Restart'],
    [/^(go to )?sleep( (the|my))?( (pc|computer|laptop))?$|স্লিপ/, () => ({ do: 'power', a: 'sleep' }), 'Sleep'],
    [/^(start|begin)( (the|my))? (slide ?show|presentation|slides)$|(স্লাইড ?শো|প্রেজেন্টেশন) শুরু/, () => key('f5'), 'Start slideshow'],
    [/^(end|stop|exit|close)( (the|my))? (slide ?show|presentation|slides)$|(স্লাইড ?শো|প্রেজেন্টেশন) (বন্ধ|শেষ)/, () => key('esc'), 'End slideshow'],
    [/^(next|forward)( slide| page)?( please)?$|(পরের|পরবর্তী|নেক্সট) স্লাইড|^(পরের|নেক্সট)$/, () => key('pgdn'), 'Next slide'],
    [/^(previous|back|go back|last)( slide| page)?$|(আগের|পূর্ববর্তী) স্লাইড|^আগের$/, () => key('pgup'), 'Previous slide'],
    [/^(black|blank)( screen)?$|কালো স্ক্রিন/, () => key('b'), 'Black screen'],
    [/^(volume up|turn (it |the volume )?up|louder|increase( the)? volume)$|(ভলিউম|সাউন্ড|শব্দ) (বাড়|আপ)/, () => rep(key('volup'), 5), 'Volume up'],
    [/^(volume down|turn (it |the volume )?down|quieter|decrease( the)? volume|lower( the)? volume)$|(ভলিউম|সাউন্ড|শব্দ) (কম|ডাউন)/, () => rep(key('voldown'), 5), 'Volume down'],
    [/^(un)?mute( (the|my))?( (sound|volume|pc|computer))?$|মিউট/, () => key('mute'), 'Mute or unmute'],
    [/^(next|skip)( (song|track|video|music))$|পরের গান/, () => key('next'), 'Next track'],
    [/^(previous|last)( (song|track|video|music))$|আগের গান/, () => key('prev'), 'Previous track'],
    [/^(play|pause|resume|stop)( (the|my))?( (music|video|song))?$|^(প্লে|পজ|গান চালাও|গান বন্ধ|গান থামাও).*$/, () => key('play'), 'Play or pause'],
    [/^(full ?screen)$|ফুল ?স্ক্রিন/, () => key('f11'), 'Full screen'],
    [/^(show|go to)( the)? desktop$|ডেস্কটপ/, () => key('d', ['win']), 'Show desktop'],
    [/^(switch|change) (window|app)s?$/, () => key('tab', ['alt']), 'Switch window'],
    [/^close( (this|the))?( (window|app))?$|উইন্ডো বন্ধ/, () => key('f4', ['alt']), 'Close window'],
    [/^(take a )?screen ?shot$|স্ক্রিন ?শট/, () => key('printscreen', ['win']), 'Screenshot'],
    [/^copy( that| this)?$|^কপি/, () => key('c', ['ctrl']), 'Copy'],
    [/^paste( that| this| it)?$|^পেস্ট/, () => key('v', ['ctrl']), 'Paste'],
    [/^undo( that| this)?$|^আনডু/, () => key('z', ['ctrl']), 'Undo'],
    [/^save( (that|this|it|file|the file))?$|^সেভ/, () => key('s', ['ctrl']), 'Save'],
    [/^select all$/, () => key('a', ['ctrl']), 'Select all'],
    [/^(press )?(enter|new line)$|^এন্টার/, () => key('enter'), 'Enter'],
    [/^(press )?(escape|cancel)$/, () => key('esc'), 'Escape'],
    [/^scroll down$|নিচে (যাও|নাম)/, () => ({ t: 'sc', x: 0, y: -600 }), 'Scroll down'],
    [/^scroll up$|উপরে (যাও|ওঠ)/, () => ({ t: 'sc', x: 0, y: 600 }), 'Scroll up'],
    [/^(left )?click$|^ক্লিক/, () => ({ t: 'cl', b: 'l' }), 'Click'],
    [/^right click$/, () => ({ t: 'cl', b: 'r' }), 'Right click'],
    [/^double click$/, () => rep({ t: 'cl', b: 'l' }, 2), 'Double click'],
  ].map(r => [new RegExp(r[0].source.normalize('NFC'), 'u'), r[1], r[2]]);
  const APPS = { 'ক্রোম': 'chrome', 'গুগল ক্রোম': 'chrome', 'ওয়ার্ড': 'word', 'এক্সেল': 'excel', 'পাওয়ারপয়েন্ট': 'powerpoint', 'পাওয়ার পয়েন্ট': 'powerpoint', 'নোটপ্যাড': 'notepad', 'ক্যালকুলেটর': 'calculator', 'সেটিংস': 'settings', 'ব্রাউজার': 'browser', 'আউটলুক': 'outlook', 'ফাইল': 'file explorer' };
  const app = s => { for (const k in APPS) if (k.normalize('NFC') === s) return APPS[k]; return s; };
  function parse(said) {
    const s = N(said);
    let m = said.normalize('NFC').trim().match(/^(?:type|write|লেখো|লিখো|লিখুন|টাইপ করো|টাইপ)\s+(.+)$/isu);
    if (m) return { act: { t: 'tx', s: m[1] }, label: 'Type: ' + m[1] };
    for (const [re, f, label] of R) if (re.test(s)) return { act: f(), label };
    m = s.match(/^(?:open|launch|start|run|ওপেন|খোলো|খুলুন)\s+(?:the |my )?(.+?)(?: (?:app|please|কর.*))?$/u) || s.match(/^(.+?)\s+(?:খোলো|খোল|খুলুন|ওপেন কর.*|চালু কর.*|open)$/u);
    if (m) { const a = app(m[1]); return { act: { t: 'open', s: a }, label: 'Open ' + a }; }
    return null;
  }
  // The recogniser offers several guesses; use the first one that is a command.
  root.parseVoice = all => { for (const s of all) { const r = parse(s); if (r) return { ...r, said: s }; } return null; };
  root.parseVoice.plain = N;
  if (typeof module !== 'undefined') module.exports = root.parseVoice;
})(typeof window === 'undefined' ? globalThis : window);
