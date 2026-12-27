#!/usr/bin/env bash
# Firma un APK. Uso: firma.sh ENTRATA.apk USCITA.apk
# Variabili: MITOS_CHIAVE (file .p12), MITOS_CHIAVE_PASSWORD
set -euo pipefail
BT=$(ls -d "${ANDROID_HOME:?}"/build-tools/3[4-6].* | sort -V | tail -1)
"$BT/apksigner" sign --ks "$MITOS_CHIAVE" --ks-type PKCS12 --ks-key-alias mitos --ks-pass env:MITOS_CHIAVE_PASSWORD --key-pass env:MITOS_CHIAVE_PASSWORD \
  --min-sdk-version 27 --v1-signing-enabled true --v2-signing-enabled true --out "$2" "$1"
"$BT/apksigner" verify --min-sdk-version 27 --print-certs "$2" | grep SHA-256
rm -f "$2.idsig"
