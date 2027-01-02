/* Finding and pairing a Bluetooth adapter or receiver from the settings and setup pages (2.29.0), instead of in Android's
   settings on the controller phone. btPair(box, kind, post, chosen): kind is obd, ecu (the HC-05) or gps; post is the
   page's own (it asks for the admin PIN when needed); chosen({ address, name, le }) puts it in the page's list. */
'use strict';
function btPair(box, kind, post, chosen) {
  const WHAT = { obd: 'OBD-II adapter', ecu: 'Bluetooth module', gps: 'GPS receiver' }[kind];
  const ON = { obd: 'Plug the adapter into the car and turn the ignition on.', ecu: 'Turn the ignition on, so the module has power.', gps: 'Switch the receiver on.' }[kind];
  const E = t => String(t ?? '').replace(/[<&"]/g, c => ({ '<': '&lt;', '&': '&amp;', '"': '&quot;' })[c]);
  let T = null, timer = null, waiting = '', all = false, note = '', drawn = '';
  box.style.cssText = 'grid-column:1/-1;margin:8px 0';
  box.innerHTML = '<button type="button" data-do="search">Find and pair ' + (kind === 'obd' ? 'an ' : 'a ') + WHAT + '…</button>' +
    '<div data-part="say" role="status" aria-live="polite" style="margin:8px 0"></div><div data-part="list"></div>' +
    '<div data-part="pin" hidden><label>Its PIN <input autocomplete="off" maxlength="16" style="max-width:9em"></label> <button type="button" data-do="pin">Pair</button></div>';
  const part = n => box.querySelector('[data-part="' + n + '"]');
  const pin = part('pin').querySelector('input');
  // typing its PIN isn't a change to the page's settings, and Enter mustn't save them
  for (const e of ['input', 'change']) pin.addEventListener(e, ev => ev.stopPropagation());
  pin.addEventListener('keydown', ev => { if (ev.key === 'Enter') { ev.preventDefault(); pair(waiting, pin.value); } });

  function draw() {
    const on = T && T.state === 'searching', busy = T && T.state === 'pairing';
    part('say').textContent = note || (T && on ? ON + ' ' + T.message : T ? T.message : '');
    box.querySelector('[data-do="search"]').disabled = !!(on || busy);
    part('pin').hidden = !(T && T.ask_pin && T.address === waiting);
    const can = T ? T.devices.filter(d => !d.le || kind === 'obd') : [];       // only the OBD link knows Bluetooth LE
    const likely = can.filter(d => d.fits.includes(kind)), other = can.filter(d => !d.fits.includes(kind));
    const row = d => '<button type="button" data-a="' + E(d.address) + '"' + (busy ? ' disabled' : '') +
      ' style="display:block;width:100%;text-align:left;margin:6px 0;min-height:48px">' + E(d.name) + ' <small>' +
      (d.le ? 'Bluetooth LE: no pairing needed' : d.paired ? 'paired already' : 'tap to pair') + '</small></button>';
    const html = likely.map(row).join('') + (other.length
      ? all || (!likely.length && !on) ? '<p style="margin:10px 0 0">Other devices nearby:</p>' + other.map(row).join('')
        : '<button type="button" data-do="all">Not there? Show the other ' + other.length + '</button>' : '') +
      (T && T.state === 'idle' && !can.length && !note ? '<p style="margin:0">Nothing found. ' + ON + ' Close any other app that uses it, then search again.</p>' : '');
    if (html !== drawn) { drawn = html; part('list').innerHTML = html; }      // only when it changes: a tap isn't lost
  }
  function watch() {
    clearTimeout(timer);
    timer = setTimeout(async () => {
      if (!box.isConnected) return;
      try { T = await (await fetch('api/bluetooth')).json(); } catch (_) {}
      if (T && T.state === 'paired' && T.address === waiting) { take(T.devices.find(d => d.address === waiting)); return; }
      draw();
      if (T && (T.state === 'searching' || T.state === 'pairing')) watch();
    }, window.RD_GO ? 3000 : 1000);                                          // slower through the account site
  }
  async function ask(body) {
    note = '';
    const j = await post('api/bluetooth', body);
    if (!j.ok) { note = j.message; draw(); return false; }
    T = j;
    draw();
    watch();
    return true;
  }
  async function pair(a, code) {
    waiting = a;
    await ask({ action: 'pair', address: a, pin_code: code || '' });
  }
  async function take(d) {
    if (!d) return;
    clearTimeout(timer);
    waiting = '';
    if (T && T.state === 'searching') await post('api/bluetooth', { action: 'stop' });
    await chosen(d);
    T = null;
    note = d.name + (d.le ? ' is chosen.' : ' is paired and chosen.') + ' Now press ' + (box.dataset.save || 'Save') + '.';
    draw();
  }
  box.addEventListener('click', ev => {
    const b = ev.target.closest('button');
    if (!b) return;
    if (b.dataset.do === 'search') { all = false; pin.value = ''; waiting = ''; ask({ action: 'search' }); }
    else if (b.dataset.do === 'all') { all = true; draw(); }
    else if (b.dataset.do === 'pin') pair(waiting, pin.value);
    else if (b.dataset.a) {
      const d = T.devices.find(x => x.address === b.dataset.a);
      if (d.le || d.paired) take(d); else { pin.value = ''; pair(d.address, ''); }
    }
  });
}
