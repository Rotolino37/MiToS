#!/usr/bin/env bash
# Compila l'APK con i soli strumenti dell'SDK, senza librerie esterne.
# Uso: compila.sh USCITA.apk [--mappa file.pmtiles o file.strade, anche più volte] [--prova URL_BASE] [--nativo N]
# L'APK esce allineato ma non firmato: la firma è un passo a parte (firma.sh).
set -euo pipefail
QUI=$(cd "$(dirname "$0")" && pwd); REPO=$(dirname "$QUI")
OUT=$(realpath -m "$1"); shift
MAPPA=; PROVA=; NATIVO=$(jq -r .nativo "$REPO/versione.json")
while [ $# -gt 0 ]; do case $1 in --mappa) MAPPA="$MAPPA $(realpath "$2")";; --prova) PROVA=$2;; --nativo) NATIVO=$2;; *) echo "Opzione: $1"; exit 1;; esac; shift 2; done
SDK=${ANDROID_HOME:?}; BT=$(ls -d "$SDK"/build-tools/3[4-6].* | sort -V | tail -1); JAR=$SDK/platforms/android-34/android.jar
NOME=$(jq -r .nome "$REPO/versione.json"); SLUG=Rotolino37/MiToS
T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
mkdir -p "$T/assets/web" "$T/java/it/mitos/auto" "$T/classi" "$T/finti" "$T/dex" "$(dirname "$OUT")"
cp -r "$REPO/index.html" "$REPO/assets" "$REPO/versione.json" "$T/assets/web/"
if [ -n "$MAPPA" ]; then mkdir "$T/assets/mappe"; cp $MAPPA "$T/assets/mappe/"; fi
BASE="https://github.com/$SLUG/releases/download/"; INDICE="https://github.com/$SLUG/releases/latest/download/aggiornamento.json"
[ -n "$PROVA" ] && INDICE="$PROVA/aggiornamento.json"
cat > "$T/java/it/mitos/auto/Versioni.java" <<J
package it.mitos.auto;
final class Versioni {
    static final int NATIVO = $NATIVO;
    static final String NATIVO_NOME = "$NOME";
    static final String REPO = "$SLUG";
    static final String BASE = "$BASE";
    static final String INDICE = "$INDICE";
    private Versioni() {}
}
J
"$BT/aapt2" compile --dir "$QUI/res" -o "$T/res.zip"
"$BT/aapt2" link -I "$JAR" --manifest "$QUI/AndroidManifest.xml" --min-sdk-version 27 --target-sdk-version 27 \
  --version-code "$NATIVO" --version-name "$NOME" ${PROVA:+--debug-mode} -A "$T/assets" -0 pmtiles -0 strade -0 webp -0 woff2 -o "$T/base.apk" "$T/res.zip"
javac -Xlint:-options -encoding UTF-8 --release 8 -cp "$JAR" -d "$T/finti" $(find "$QUI/finti" -name '*.java')
javac -Xlint:-options -encoding UTF-8 --release 8 -cp "$JAR:$T/finti" -d "$T/classi" $(find "$QUI/src" "$T/java" -name '*.java')
"$BT/d8" --release --min-api 27 --lib "$JAR" --classpath "$T/finti" --output "$T/dex" $(find "$T/classi" -name '*.class')
(cd "$T/dex" && zip -q "$T/base.apk" classes.dex)
"$BT/zipalign" -f -p 4 "$T/base.apk" "$OUT"
ls -l "$OUT"
