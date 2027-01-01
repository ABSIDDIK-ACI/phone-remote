// Shows the page in Bangla. The page itself is written in English, and every text is exchanged as it appears.
(function (root) {
  let forms = null;
  /** The Bangla for an English text, or the same text when there is none. */
  function say(s) {
    const B = root.BN, t = s.trim(); if (!t || !/[A-Za-z]/.test(t)) return s;
    const one = x => {
      if (Object.prototype.hasOwnProperty.call(B.words, x)) return B.words[x];
      forms = forms || B.forms.map(f => [new RegExp('^' + f[0] + '$', 's'), f[1]]);
      for (const [re, to] of forms) { const m = x.match(re); if (m) return to.replace(/\$(\d)/g, (_, n) => m[n]); }
      return null;
    };
    let r = one(t);
    if (r === null) { const p = t.split(/(?<=[.?!]) (?=[A-Z])/); if (p.length > 1) r = p.map(x => one(x) ?? x).join(' '); }
    return r === null ? s : s.replace(t, () => r);
  }
  root.say = say;
  // Names, files and what people wrote themselves stay as they are.
  const OWN = '#name,#hops,#pclist b,#moves b,#slist b,#blist .it b,#plist b,#bpath,#ppath,#winlist .it,#ptitle,#partist,#clist b,#mybtns,#mysay .ex,#ex,style,script,[data-lang]';
  const own = e => !e || !!e.closest(OWN);
  function text(n) { if (own(n.parentElement)) return; const v = say(n.data); if (v !== n.data) n.data = v; }
  function attrs(e) { for (const a of ['placeholder', 'aria-label']) if (e.hasAttribute(a)) { const s = e.getAttribute(a), v = say(s); if (v !== s) e.setAttribute(a, v); } }
  function tree(n) {
    if (n.nodeType === 3) return text(n); if (n.nodeType !== 1 || own(n)) return;
    attrs(n); n.querySelectorAll('[placeholder],[aria-label]').forEach(attrs);
    const w = document.createTreeWalker(n, 4); while (w.nextNode()) text(w.currentNode);
  }
  let on = false;
  root.language = l => {
    if (on || l !== 'bn') { if (on && l !== 'bn') location.reload(); return; } // the page starts in English
    on = true; document.documentElement.lang = 'bn'; tree(document.body);
    new MutationObserver(l => { for (const m of l) if (m.type === 'characterData') text(m.target); else if (m.type === 'attributes') attrs(m.target); else m.addedNodes.forEach(tree); })
      .observe(document.body, { subtree: true, childList: true, characterData: true, attributes: true, attributeFilter: ['placeholder', 'aria-label'] });
  };
})(window);
