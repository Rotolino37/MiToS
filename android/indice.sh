#!/usr/bin/env bash
# Scrive aggiornamento.json. Uso: indice.sh CONTENUTI.zip APP.apk URL_BASE > aggiornamento.json
# Numeri: CN e AN se diversi da versione.json (servono solo alle prove).
set -euo pipefail
V=$(cd "$(dirname "$0")/.." && pwd)/versione.json
jq -n --arg nome "${NOME:-$(jq -r .nome "$V")}" --arg b "$3" --argjson cn "${CN:-$(jq .contenuti "$V")}" --argjson an "${AN:-$(jq .nativo "$V")}" --argjson min "$(jq .nativo_min "$V")" \
 --arg cf "$(basename "$1")" --argjson cb "$(stat -c%s "$1")" --arg cs "$(sha256sum "$1" | cut -d' ' -f1)" \
 --arg af "$(basename "$2")" --argjson ab "$(stat -c%s "$2")" --arg as "$(sha256sum "$2" | cut -d' ' -f1)" \
 '{formato:1,nome:$nome,contenuti:{n:$cn,nativo_min:$min,url:($b+"/"+$cf),byte:$cb,sha256:$cs},apk:{n:$an,url:($b+"/"+$af),byte:$ab,sha256:$as}}'
