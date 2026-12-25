#!/bin/bash
# Tests the app's core on a computer (no Android needed): compares it with the Pi programs and sends to a local
# broker that wants client certificates, as AWS IoT does, and uploads logs to stand-ins for S3 and the IoT
# credentials provider. Needs Java 17+, python3 (with botocore), openssl and mosquitto, and the
# pidash, pitrack and pitrip folders next to this project's folder.
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"; root="$(dirname "$here")"; parent="$(dirname "$root")"
work="$(mktemp -d)"; trap 'kill $(cat "$work/mosq.pid" "$work/mock.pid" "$work/ossl.pid" 2>/dev/null) 2>/dev/null || true; rm -rf "$work"' EXIT
python3 "$here/make_fixtures.py" "$parent/pidash" "$parent/pitrack" "$parent/pitrip" "$here/fixtures"
javac --release 8 -Xlint:-options -d "$work/core" $(find "$root/shared/src/main/java/uk/co/rallytracker/dash/core" "$here/src" -name '*.java')
# the Android parts, against stand-ins for Android's classes: catches mistakes without the Android SDK
javac --release 8 -Xlint:-options -d "$work/android" $(find "$here/stubs" "$root/shared/src/main/java" "$root/controller/src/main/java" "$root/display/src/main/java" "$root/camera/src/main/java" -name '*.java')
args=("$here/fixtures")
if command -v mosquitto >/dev/null && command -v openssl >/dev/null; then
  python3 - "$work" "$parent/pitrack" <<'PY'
import sys; sys.path[:0] = [sys.argv[2], sys.argv[2] + '/tests']
import test_pitrack as t
d = sys.argv[1]; p = t.make_pki(d, 'device'); t.make_pki(d, 'server')
open(d + '/Secrets.h', 'w').write(t.raw_style(p, 'localhost', 'rally_tracker'))
PY
  port=$((20000 + RANDOM % 20000))
  printf 'persistence false\nlog_dest none\nlistener %s 127.0.0.1\ncafile %s/ca.pem\ncertfile %s/server.pem\nkeyfile %s/server.key\nrequire_certificate true\nuse_identity_as_username true\nallow_anonymous false\n' \
    "$port" "$work" "$work" "$work" > "$work/m.conf"
  [ "$(id -u)" = 0 ] && echo 'user root' >> "$work/m.conf"
  mosquitto -c "$work/m.conf" & echo $! > "$work/mosq.pid"; sleep 1
  cport=$((port + 1)); sport=$((port + 2))
  python3 "$here/mock_aws.py" "$work" "$cport" "$sport" > "$work/mock.log" 2>&1 & echo $! > "$work/mock.pid"
  for i in $(seq 50); do grep -q ready "$work/mock.log" && break; sleep 0.1; done
  # a server that lists other authorities when asking for the client certificate, as the AWS IoT credentials
  # endpoint does: the device certificate must still be sent
  openssl req -x509 -newkey rsa:2048 -nodes -keyout "$work/other.key" -out "$work/other.pem" -days 2 -subj "/CN=Other CA" 2>/dev/null
  oport=$((port + 3))
  openssl s_server -accept "$oport" -cert "$work/server.pem" -key "$work/server.key" -CAfile "$work/other.pem" \
    -verifyCAfile "$work/ca.pem" -Verify 1 -verify_return_error -www > /dev/null 2>&1 & echo $! > "$work/ossl.pid"
  args+=("$work" "$port" "$cport" "$sport" "$oport")
else
  echo "mosquitto or openssl missing: skipping the AWS test"
fi
java -cp "$work/core" dev.Tests "${args[@]}"
