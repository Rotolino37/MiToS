#!/usr/bin/env bash
# Compila le app finte per l'emulatore. Uso: finto.sh USCITA.apk [finto|finta_radio|finto_carlink]
set -euo pipefail
QUI=$(cd "$(dirname "$0")" && pwd); SDK=${ANDROID_HOME:?}; BT=$(ls -d "$SDK"/build-tools/3[4-6].* | sort -V | tail -1); JAR=$SDK/platforms/android-34/android.jar
T=$(mktemp -d); mkdir "$T/c" "$T/d"
"$BT/aapt2" link -I "$JAR" --manifest "$QUI/${2:-finto}/AndroidManifest.xml" --min-sdk-version 27 --target-sdk-version 27 -o "$T/b.apk"
javac -Xlint:-options --release 8 -cp "$JAR" -d "$T/c" $(find "$QUI/${2:-finto}/src" -name '*.java')
"$BT/d8" --release --min-api 27 --lib "$JAR" --output "$T/d" $(find "$T/c" -name '*.class')
(cd "$T/d" && zip -q "$T/b.apk" classes.dex); "$BT/zipalign" -f 4 "$T/b.apk" "$1"
