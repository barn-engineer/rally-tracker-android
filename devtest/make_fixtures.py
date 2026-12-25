"""Writes the fixtures the Java tests compare against: what the Pi programs (pidash, pitrack, pitrip) produce for
the same input. Run from anywhere: python3 make_fixtures.py <pidash dir> <pitrack dir> <pitrip dir> <out dir>"""
import json, os, random, sys, datetime
pidash_dir, pitrack_dir, pitrip_dir, out = sys.argv[1:5]
sys.path[:0] = [pidash_dir, pitrack_dir, pitrip_dir]
import pidash, pitrack, pitrip

rnd = random.Random(7)

# 1. ECU frames: the simulator's values at many moments, and random bytes
frames = []
sim = pidash.SimEngine(0.0)
for i in range(40):
    v = sim.values(i * 0.9)
    data = pidash.encode(v)
    frames.append(data)
for i in range(20):
    frames.append(bytes(rnd.randrange(256) for _ in range(123)))
dec = []
for d in frames:
    for lb in (74, None):
        dec.append({'hex': d.hex(), 'launch_byte': -1 if lb is None else lb, 'squirts': 2,
                    'plausible': pidash.plausible(d), 'decoded': pidash.decode(d, 2, lb)})
json.dump(dec, open(os.path.join(out, 'decode.json'), 'w'))

# 2. AWS messages
msgs = []
for i in range(40):
    ms = 1797000000000 + rnd.randrange(10 ** 9) // 1000 * 1000 + (0 if i % 2 else rnd.randrange(1000))
    lat, lon = rnd.uniform(-60, 60), rnd.uniform(-179, 179)
    sms = rnd.choice([0.0, rnd.uniform(0, 70)])
    course = None if i % 3 == 0 else rnd.uniform(0, 359.9)
    alt = None if i % 4 == 0 else round(rnd.uniform(-20, 900), 1)
    sats = None if i % 5 == 0 else rnd.randrange(3, 20)
    hdop = None if i % 6 == 0 else round(rnd.uniform(0.5, 9), 1)
    utc = datetime.datetime.fromtimestamp(ms / 1000, datetime.timezone.utc)
    f = pitrack.Fix(utc, lat, lon, sms * 3600 / 1609.344, course, sats, hdop, 1, alt)
    ecu = ','.join('%02X' % rnd.randrange(256) for _ in range(rnd.choice([0, 40, 123])))
    extra = ['gps_ms', 'alt', 'sats', 'hdop', 'course']
    msgs.append({'ms': ms, 'lat': lat, 'lon': lon, 'speed_ms': sms, 'course': course, 'alt': alt, 'sats': sats,
                 'hdop': hdop, 'ecu': ecu, 'extra': extra, 'expect': pitrack.build_message(f, ecu, extra)})
json.dump(msgs, open(os.path.join(out, 'messages.json'), 'w'))

# 3. Trip distance: a drive with stops, a glitch, short and long gaps, poor fixes
cfg = pitrip.Config(None)
t = [0.0]
trip = pitrip.Trip(cfg, mono=lambda: t[0])
fixes = []
ms, lat, lon, v = 1797000000000, 52.6, 1.3, 0.0
for i in range(600):
    step = 1000
    if i in (200, 400):
        step = 8000          # a gap
    if i == 500:
        step = 90000         # too long
    ms += step
    t[0] += step / 1000
    if 50 < i < 60 or 300 < i < 320:
        v = max(0.0, v - 6)  # stopping
    else:
        v = min(35.0, v + 2.5 + rnd.uniform(-1, 1))
    if i == 250:
        vv = 120.0           # glitch
    else:
        vv = v
    hd = 12.0 if i % 97 == 0 else 0.9
    lat += v * step / 1000 / 111320 * 0.7
    lon += v * step / 1000 / 67000 * 0.7
    fx = {'t': 'fix', 'ms': ms, 'lat': lat, 'lon': lon, 'speed_mph': vv * 3600 / 1609.344, 'sats': 9, 'hdop': hd, 'quality': 1}
    trip.feed(fx)
    fixes.append({'ms': ms, 'lat': lat, 'lon': lon, 'speed_ms': vv, 'sats': 9, 'hdop': hd})
json.dump({'fixes': fixes, 'total_m': trip.total(), 'gaps': trip.gaps}, open(os.path.join(out, 'trip.json'), 'w'))
print('fixtures: %d frames, %d messages, trip %.1f m' % (len(dec), len(msgs), trip.total()))

# 4. NMEA sentences from a receiver: what pitrack makes of them
def nmea(body):
    x = 0
    for ch in body:
        x ^= ord(ch)
    return '$%s*%02X' % (body, x)

lines, expect = [], []
p = pitrack.Nmea()
t0 = datetime.datetime(2026, 12, 14, 23, 59, 58, tzinfo=datetime.timezone.utc)
for i in range(30):
    t = t0 + datetime.timedelta(milliseconds=100 * i)
    lat, lon = 52.6 + i * 1e-4, -1.3 - i * 1e-4
    la = '%02d%07.4f' % (int(lat), (lat % 1) * 60)
    lo = '%03d%07.4f' % (int(abs(lon)), (abs(lon) % 1) * 60)
    hms = t.strftime('%H%M%S') + '.%02d' % (t.microsecond // 10000)
    talker = 'GN' if i % 2 else 'GP'
    batch = [nmea('%sGGA,%s,%s,N,%s,W,1,%d,%.1f,%.1f,M,47.0,M,,' % (talker, hms, la, lo, 7 + i % 5, 0.8 + i / 10, 30 + i)),
             nmea('%sRMC,%s,%s,%s,N,%s,W,%.2f,%s,%s,,,A' % (talker, hms, 'V' if i == 3 else 'A', la, lo, i * 1.7,
                                                           '' if i % 4 == 0 else '%.1f' % (i * 11.5), t.strftime('%d%m%y')))]
    if i == 7:
        batch.append('$GPRMC,bad,checksum*00')
    if i == 9:
        batch.append('garbage line')
    for ln in batch:
        lines.append(ln)
        f = p.feed(ln)
        if f is not None:
            expect.append({'ms': round(f.utc.timestamp() * 1000), 'lat': f.lat, 'lon': f.lon, 'speed_mph': f.speed_mph,
                           'course': f.course, 'sats': f.sats, 'hdop': f.hdop, 'alt': f.alt})
json.dump({'lines': lines, 'fixes': expect}, open(os.path.join(out, 'nmea.json'), 'w'))
print('nmea: %d lines, %d fixes' % (len(lines), len(expect)))
