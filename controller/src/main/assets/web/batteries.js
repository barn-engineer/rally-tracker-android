/* 2.21.0: the batteries of the car's devices, on the dashboard and the trip meter. One file for both pages, sized by the
   text around it and in the page's own colours.
     RallyBatteries(el, [{ name, pct, charging }])   draws them in el; hidden when there are none
   A battery turns red at 20% or less when it isn't charging, and at 10% or less even when it is: a weak car charger
   can say it's charging while the battery still runs down. Red ones come first. */
(function () {
  const css = document.createElement('style');
  css.textContent = `
.bats { display: flex; flex-wrap: wrap; justify-content: flex-end; gap: .2em .8em; min-width: 0; line-height: 1.1; white-space: nowrap; }
.bats[hidden] { display: none; }
.bat { display: inline-flex; align-items: center; gap: .35em; padding: 0 .25em; border-radius: .2em; }
.bat span { flex: 1; }
.bat b { font-weight: 600; font-variant-numeric: tabular-nums; }
.bat svg { height: .8em; width: 1.6em; flex: none; }
.bat.low { background: var(--alarm-bg, var(--hot)); color: var(--alarm-ink, var(--hot-ink)); }`;
  document.head.appendChild(css);

  const isLow = b => b.pct <= 10 || (b.pct <= 20 && !b.charging);
  let shown = null;
  window.RallyBatteries = (el, list) => {
    const l = (list || []).slice().sort((a, b) => isLow(b) - isLow(a));
    const key = JSON.stringify(l);
    if (key === shown) return;             // the dashboard asks many times a second; a battery changes every few minutes
    shown = key;
    el.hidden = !l.length;
    el.textContent = '';
    for (const b of l) {
      const x = document.createElement('span');
      x.className = 'bat' + (isLow(b) ? ' low' : '');
      x.title = b.name + ' battery ' + b.pct + '%' + (b.charging ? ', charging' : '');
      // the battery's outline, filled as far as it's charged; a lightning bolt beside it while it's charging
      x.innerHTML = '<span></span><b></b><svg viewBox="0 0 32 16" aria-hidden="true">' +
        '<rect x="1" y="2" width="19" height="12" rx="2" fill="none" stroke="currentColor" stroke-width="2"/>' +
        '<rect x="20" y="5.5" width="2.5" height="5" fill="currentColor"/>' +
        '<rect x="3" y="4" width="' + (15 * b.pct / 100).toFixed(1) + '" height="8" fill="currentColor"/>' +
        (b.charging ? '<path d="M29 0 L24 9 H27.5 L26 16 L32 6.5 H28.5 Z" fill="currentColor"/>' : '') + '</svg>';
      x.firstChild.textContent = b.name;
      x.querySelector('b').textContent = b.pct + '%';
      el.appendChild(x);
    }
  };
})();
