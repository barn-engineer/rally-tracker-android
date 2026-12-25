#!/bin/bash
# Makes throwaway certificates for the tests, in the folder given: an authority (ca.pem), a certificate from it for
# the stand-in servers (server.pem, server.key) and one for the car (device.pem, device.key), and Secrets.h, the
# header the car's identity comes in, holding the car's. They last two days and are never used for anything real.
# bash make_pki.sh <out dir> <thing name>
set -euo pipefail
d="$1"; thing="$2"
log="$d/pki.log"; trap 'code=$?; [ $code = 0 ] || cat "$log" >&2' EXIT

openssl req -x509 -newkey rsa:2048 -nodes -keyout "$d/ca.key" -out "$d/ca.pem" -days 2 -subj "/CN=RallyDash Test CA" 2>"$log"

issue() {  # <file name> <common name> <extensions>
  openssl req -new -newkey rsa:2048 -nodes -keyout "$d/$1.p8" -out "$d/$1.csr" -subj "/CN=$2" 2>>"$log"
  printf '%s\n' "$3" > "$d/$1.ext"
  openssl x509 -req -in "$d/$1.csr" -CA "$d/ca.pem" -CAkey "$d/ca.key" -set_serial "0x$(openssl rand -hex 8)" \
    -days 2 -sha256 -extfile "$d/$1.ext" -out "$d/$1.pem" 2>>"$log"
  # the older "BEGIN RSA PRIVATE KEY" form, because that is how AWS IoT gives a car its key
  openssl pkey -in "$d/$1.p8" -traditional -out "$d/$1.key" 2>>"$log"
}
# Java checks the server's name against the certificate, so it has to say localhost
issue server localhost "subjectAltName=DNS:localhost,IP:127.0.0.1"
issue device "$thing" "extendedKeyUsage=clientAuth"

{
  printf '#define THINGNAME "%s"\n' "$thing"
  printf 'static const char AWS_CERT_CA[] PROGMEM = R"EOF(\n%s\n)EOF";\n' "$(cat "$d/ca.pem")"
  printf 'static const char AWS_CERT_CRT[] PROGMEM = R"KEY(\n%s\n)KEY";\n' "$(cat "$d/device.pem")"
  printf 'static const char AWS_CERT_PRIVATE[] PROGMEM = R"KEY(\n%s\n)KEY";\n' "$(cat "$d/device.key")"
} > "$d/Secrets.h"
