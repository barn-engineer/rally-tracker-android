/* The values a dashboard gauge can show. Shared by the dashboard and the settings page (and usable as-is by the
   Rally Tracker web app). Each one:
     id      what the settings keep (dash_tiles: [{f: id, warn, alarm}, ...])
     group   for the settings page's list
     label, unit, digits (seven-segment digits, decimals included), dp (decimals)
     get(e, s)  the value: e = the decoded engine data (Speeduino, OBD-II or CAN), s = the whole dashboard message
     sub(e)  optional small text top right
     alarm   the built-in alarm that colours it (RallyDash works these out; see Speeduino.alarms)
     low     its limits are "below" (battery, fuel), not "above"
     abs     its limits apply either way (g, trims, yaw)
     src     which cars have it: speeduino, obd, can (or several, with spaces), any (GPS and motion), or (not given) any car with engine data
   STOCK is the layout as shipped for a Speeduino car; stockFor(source) gives each kind of car its own. */
(function () {
  const n = v => (typeof v === 'number' && !Number.isNaN(v) ? v : null);
  const r = v => (n(v) === null ? null : Math.round(v));
  const FIELDS = [
    // engine: Speeduino and OBD-II
    { id: 'clt', group: 'Engine', label: 'Coolant', unit: '°C', digits: 3, get: e => n(e.clt_c), alarm: 'clt' },
    { id: 'iat', group: 'Engine', label: 'Inlet air', unit: '°C', digits: 3, get: e => n(e.iat_c), alarm: 'iat' },
    { id: 'afr', group: 'Engine', label: 'Air–fuel', unit: '', digits: 3, dp: 1, get: e => n(e.afr) || null, alarm: 'afr',
      sub: e => typeof e.afr_target === 'number' ? 'target ' + e.afr_target.toFixed(1) : '' },
    { id: 'bat', group: 'Engine', label: 'Battery', unit: 'V', digits: 3, dp: 1, get: e => n(e.battery_v), alarm: 'bat', low: true },
    { id: 'map', group: 'Engine', label: 'Manifold', unit: 'kPa', digits: 3, get: e => n(e.map_kpa) },
    { id: 'tps', group: 'Engine', label: 'Throttle', unit: '%', digits: 3, get: e => r(e.tps_pct) },
    { id: 'adv', group: 'Engine', label: 'Ignition', unit: '°', digits: 3, get: e => n(e.advance_deg), sub: () => 'advance' },
    { id: 'duty', group: 'Engine', src: 'speeduino can', label: 'Injector duty', unit: '%', digits: 3, get: e => r(e.inj_duty_pct),
      // an OBD-II car has no injector duty: show its engine load instead
      alt: { when: e => e.inj_duty_pct === undefined && e.load_pct !== undefined, label: 'Engine load', get: e => r(e.load_pct) } },
    { id: 'rpm', group: 'Engine', label: 'Engine rpm', unit: '', digits: 4, get: e => n(e.rpm) },
    // Speeduino only
    { id: 'afr_target', group: 'More engine values', src: 'speeduino can', label: 'AFR target', unit: '', digits: 3, dp: 1, get: e => n(e.afr_target) },
    { id: 've', group: 'Speeduino', src: 'speeduino', label: 'VE', unit: '%', digits: 3, get: e => n(e.ve_pct) },
    { id: 'ego', group: 'Speeduino', src: 'speeduino', label: 'EGO correction', unit: '%', digits: 3, get: e => n(e.ego_corr_pct) },
    { id: 'pw', group: 'More engine values', src: 'speeduino can', label: 'Pulse width', unit: 'ms', digits: 3, dp: 1, get: e => n(e.pw1_ms) },
    { id: 'dwell', group: 'Speeduino', src: 'speeduino', label: 'Dwell', unit: 'ms', digits: 3, dp: 1, get: e => n(e.dwell_ms) },
    { id: 'boost_target', group: 'More engine values', src: 'speeduino can', label: 'Boost target', unit: 'kPa', digits: 3, get: e => n(e.boost_target_kpa) },
    { id: 'boost_duty', group: 'Speeduino', src: 'speeduino', label: 'Boost duty', unit: '%', digits: 3, get: e => n(e.boost_duty_pct) },
    { id: 'baro', group: 'More engine values', src: 'speeduino can', label: 'Barometer', unit: 'kPa', digits: 3, get: e => n(e.baro_kpa) },
    { id: 'fuel_press', group: 'More engine values', src: 'speeduino can', label: 'Fuel pressure', unit: 'psi', digits: 3, get: e => n(e.fuel_pressure) },
    { id: 'oil_press', group: 'More engine values', src: 'speeduino can', label: 'Oil pressure', unit: 'psi', digits: 3, get: e => n(e.oil_pressure) },
    { id: 'fuel_temp', group: 'More engine values', src: 'speeduino can', label: 'Fuel temp', unit: '°C', digits: 3, get: e => n(e.fuel_temp_c) },
    { id: 'vss', group: 'Speeduino', src: 'speeduino', label: 'ECU speed', unit: 'mph', digits: 3, get: e => n(e.vss) },
    // OBD-II only
    { id: 'load', group: 'More engine values', src: 'obd can', label: 'Engine load', unit: '%', digits: 3, get: e => r(e.load_pct) },
    { id: 'maf', group: 'More engine values', src: 'obd can', label: 'Air flow', unit: 'g/s', digits: 4, dp: 1, get: e => n(e.maf_gs) },
    { id: 'stft', group: 'More engine values', src: 'obd can', label: 'Fuel trim short', unit: '%', digits: 3, get: e => r(e.stft_pct), abs: true },
    { id: 'ltft', group: 'More engine values', src: 'obd can', label: 'Fuel trim long', unit: '%', digits: 3, get: e => r(e.ltft_pct), abs: true },
    { id: 'oil_c', group: 'More engine values', src: 'obd can', label: 'Oil temp', unit: '°C', digits: 3, get: e => n(e.oil_c) },
    { id: 'fuel_lvl', group: 'More engine values', src: 'obd can', label: 'Fuel level', unit: '%', digits: 3, get: e => r(e.fuel_pct), low: true },
    { id: 'obd_kmh', group: 'More engine values', src: 'obd can', label: 'Car speed', unit: 'km/h', digits: 3, get: e => n(e.obd_kmh) },
    // motion sensors (once calibrated)
    { id: 'g_lon', group: 'Motion', src: 'any', label: 'Accel / brake', unit: 'g', digits: 3, dp: 2, get: (e, s) => s.mo ? s.mo.long_g : null, abs: true },
    { id: 'g_lat', group: 'Motion', src: 'any', label: 'Cornering', unit: 'g', digits: 3, dp: 2, get: (e, s) => s.mo ? Math.abs(s.mo.lat_g) : null, abs: true,
      sub: (e, s) => s.mo && Math.abs(s.mo.lat_g) >= 0.05 ? (s.mo.lat_g > 0 ? 'left' : 'right') : '' },
    { id: 'g_vert', group: 'Motion', src: 'any', label: 'Vertical', unit: 'g', digits: 3, dp: 2, get: (e, s) => s.mo ? s.mo.vert_g : null },
    { id: 'yaw', group: 'Motion', src: 'any', label: 'Yaw rate', unit: '°/s', digits: 3, get: (e, s) => s.mo ? r(Math.abs(s.mo.yaw)) : null, abs: true },
    // GPS
    { id: 'gps_speed', group: 'GPS', src: 'any', label: 'GPS speed', unit: 'mph', digits: 3, get: (e, s) => s.gpsd ? r(s.gpsd.mph) : null },
    { id: 'gps_kmh', group: 'GPS', src: 'any', label: 'GPS speed', unit: 'km/h', digits: 3, get: (e, s) => s.gpsd ? r(s.gpsd.kmh) : null },
    { id: 'heading', group: 'GPS', src: 'any', label: 'Heading', unit: '°', digits: 3, get: (e, s) => s.gpsd ? r(s.gpsd.course) : null },
    { id: 'alt', group: 'GPS', src: 'any', label: 'Altitude', unit: 'm', digits: 4, get: (e, s) => s.gpsd ? r(s.gpsd.alt) : null },
    { id: 'sats', group: 'GPS', src: 'any', label: 'Satellites', unit: '', digits: 2, get: (e, s) => s.gpsd ? s.gpsd.sats : null },
  ];
  const STOCK = ['clt', 'iat', 'afr', 'bat', 'map', 'tps', 'adv', 'duty'];
  const STOCKS = {
    speeduino: STOCK,
    obd: ['clt', 'iat', 'bat', 'load', 'map', 'tps', 'adv', 'maf'],
    can: ['clt', 'iat', 'afr', 'bat', 'map', 'tps', 'adv', 'obd_kmh'],
    none: ['gps_speed', 'heading', 'alt', 'sats', 'g_lon', 'g_lat', 'g_vert', 'yaw'],
  };
  const stockFor = source => STOCKS[source] || STOCK;
  /* The kind of car from the engine link setting. */
  const sourceOf = link => (link === 'obd' || link === 'obd_sim' ? 'obd' : link === 'can' || link === 'can_sim' ? 'can' : link === 'off' ? 'none' : 'speeduino');
  /* Whether a car of this kind has the value (or light). */
  const has = (item, source) => !item.src ? source !== 'none' : item.src === 'any' || item.src.split(' ').includes(source);

  /* Status lights: the Speeduino's status bits, shown as a row of lamps under the gauges. get(e, s) gives
     null (no data: unlit), false (off), true (on, in the light's colour) or {lvl, text} (on, with its own colour
     and words). colour: on (the dash's ink), good, warn or alarm. Only Speeduino cars have these bits. */
  const b = (m, k) => (m && typeof m[k] === 'boolean' ? m[k] : null);
  const any = (...v) => (v.every(x => x === null) ? null : v.some(x => x === true));
  const LAMPS = [
    { id: 'sync', group: 'Engine', src: 'speeduino', label: 'SYNC', colour: 'good', get: e => {
      const s2 = e.status2, s3 = e.status3;
      if (!s2) return null;
      if (!s2.sync) return e.rpm > 0 ? { lvl: 'alarm', text: 'NO SYNC' } : false;
      return s3 && s3.half_sync ? { lvl: 'warn', text: 'HALF SYNC' } : { lvl: 'good', text: 'FULL SYNC' };
    } },
    { id: 'running', group: 'Engine', src: 'speeduino', label: 'RUNNING', colour: 'good', get: e => b(e.engine, 'running') },
    { id: 'cranking', group: 'Engine', src: 'speeduino', label: 'CRANKING', colour: 'on', get: e => b(e.engine, 'cranking') },
    { id: 'ase', group: 'Fuel', src: 'speeduino', label: 'ASE', colour: 'on', get: e => b(e.engine, 'after_start') },
    { id: 'wue', group: 'Fuel', src: 'speeduino', label: 'WUE', colour: 'on', get: e => b(e.engine, 'warmup') },
    { id: 'accel', group: 'Fuel', src: 'speeduino', label: 'ACCEL', colour: 'on', get: e => any(b(e.engine, 'tps_ae'), b(e.engine, 'map_ae')) },
    { id: 'decel', group: 'Fuel', src: 'speeduino', label: 'DECEL', colour: 'on', get: e => any(b(e.engine, 'tps_de'), b(e.engine, 'map_de')) },
    { id: 'dfco', group: 'Fuel', src: 'speeduino', label: 'DFCO', colour: 'on', get: e => b(e.status1, 'dfco') },
    { id: 'fuel2', group: 'Fuel', src: 'speeduino', label: 'FUEL 2', colour: 'on', get: e => b(e.status3, 'fuel2') },
    { id: 'idle', group: 'Engine', src: 'speeduino', label: 'IDLE CTRL', colour: 'on', get: e => b(e.status2, 'idle_control') },
    { id: 'fan', group: 'Engine', src: 'speeduino', label: 'FAN', colour: 'good', get: e => b(e.status4, 'fan') },
    { id: 'rev_limit', group: 'Limits', src: 'speeduino', label: 'REV LIMIT', colour: 'warn', get: e => any(b(e.status2, 'hard_limit'), b(e.status2, 'soft_limit')) },
    { id: 'launch', group: 'Limits', src: 'speeduino', label: 'LAUNCH', colour: 'warn', get: e => any(b(e.status2, 'launch_hard'), b(e.status2, 'launch_soft')) },
    { id: 'boost_cut', group: 'Limits', src: 'speeduino', label: 'BOOST CUT', colour: 'warn', get: e => any(b(e.status2, 'boost_cut'), b(e.status1, 'boost_cut_fuel')) },
    { id: 'protect', group: 'Limits', src: 'speeduino', label: 'PROTECT', colour: 'alarm', get: e => {
      const p = e.protect;
      if (!p) return null;
      const why = ['rpm', 'map', 'oil', 'afr', 'coolant'].filter(k => p[k]);
      return why.length ? { lvl: 'alarm', text: 'PROTECT ' + why.join(' ').toUpperCase() } : false;
    } },
    { id: 'error', group: 'Limits', src: 'speeduino', label: 'ECU ERROR', colour: 'alarm', get: e => b(e.status2, 'error') },
    { id: 'clutch', group: 'Launch mod', src: 'speeduino', label: 'CLUTCH', colour: 'on', get: e => b(e.launch, 'clutch') },
    { id: 'armed', group: 'Launch mod', src: 'speeduino', label: 'ARMED', colour: 'good', get: e => b(e.launch, 'armed') },
    { id: 'nitrous', group: 'Other', src: 'speeduino', label: 'NITROUS', colour: 'on', get: e => b(e.status3, 'nitrous') },
    { id: 'staging', group: 'Other', src: 'speeduino', label: 'STAGING', colour: 'on', get: e => b(e.status4, 'staging') },
    { id: 'vvt_error', group: 'Other', src: 'speeduino', label: 'VVT ERROR', colour: 'alarm', get: e => any(b(e.status4, 'vvt1_error'), b(e.status4, 'vvt2_error')) },
  ];
  for (let k = 1; k <= 8; k++) {
    LAMPS.push({ id: 'out' + k, group: 'Programmable outputs', src: 'speeduino', label: 'OUTPUT ' + k, colour: 'on',
      get: e => (Array.isArray(e.outputs) ? !!e.outputs[k - 1] : null) });
  }
  const lampById = {};
  LAMPS.forEach(l => { lampById[l.id] = l; });
  /* The lights to draw: [{lamp, label}]. Unknown ids are skipped. */
  function lamps(list) {
    return (list || []).filter(t => lampById[t.f]).map(t => ({ lamp: lampById[t.f], label: t.label || lampById[t.f].label }));
  }
  /* A light now: {lvl: '' (off) or on/good/warn/alarm, text}. */
  function lampState(L, e, s) {
    let v = null;
    try { v = e ? L.lamp.get(e, s) : null; } catch (_) {}
    if (v && typeof v === 'object') return { lvl: v.lvl, text: L.label === L.lamp.label ? v.text : L.label };
    return { lvl: v === true ? L.lamp.colour : '', text: L.label, nd: v === null };
  }
  const byId = {};
  FIELDS.forEach(f => { byId[f.id] = f; });
  /* The gauges to draw: [{field, warn, alarm}], the stock eight when tiles is empty. Unknown ids are skipped. */
  function layout(tiles, source) {
    const list = tiles && tiles.length ? tiles : stockFor(source).map(f => ({ f }));
    return list.filter(t => byId[t.f]).map(t => ({ field: byId[t.f], warn: t.warn ?? null, alarm: t.alarm ?? null }));
  }
  /* 'alarm', 'warn' or '' for a value against a gauge's own limits. */
  function level(t, v) {
    if (v === null || v === undefined) return '';
    const x = t.field.abs ? Math.abs(v) : v;
    const past = lim => lim !== null && (t.field.low ? x <= lim : x >= lim);
    return past(t.alarm) ? 'alarm' : past(t.warn) ? 'warn' : '';
  }
  window.RallyFields = { FIELDS, STOCK, STOCKS, stockFor, sourceOf, has, byId, layout, level, LAMPS, lampById, lamps, lampState };
})();
