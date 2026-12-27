#!/usr/bin/env bash
# Contenuti (pagina, script, immagini) in uno zip. Uso: pacchetto.sh USCITA.zip [numero] [nome]
set -euo pipefail
REPO=$(cd "$(dirname "$0")/.." && pwd); OUT=$(realpath -m "$1"); T=$(mktemp -d)
cp -r "$REPO/index.html" "$REPO/assets" "$T/"
jq -c --argjson n "${2:-$(jq .contenuti "$REPO/versione.json")}" --arg nome "${3:-$(jq -r .nome "$REPO/versione.json")}" '.contenuti=$n|.nome=$nome' "$REPO/versione.json" > "$T/versione.json"
rm -f "$OUT"; (cd "$T" && find . -exec touch -t 202001010000 {} + && find . -type f | LC_ALL=C sort | zip -q -X "$OUT" -@); ls -l "$OUT"
