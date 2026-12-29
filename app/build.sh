#!/bin/bash
# Builds the installer app from bin/. Usage: ANDROID_HOME=... JAVA_HOME=... KEYSTORE=... KEYPASS=... app/build.sh out.apk (Git Bash, Linux or macOS)
set -e; OUT="$(cd "$(dirname "$1")"; pwd)/$(basename "$1")"; : "${KEYSTORE:?}" "${KEYPASS:?}"; cd "$(dirname "$0")"
BT=$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -1); AJ=$(ls -d "$ANDROID_HOME"/platforms/android-*/android.jar | sort -V | tail -1)
p(){ if command -v cygpath >/dev/null; then cygpath -m "$1"; else echo "$1"; fi; }
SEP=:; command -v cygpath >/dev/null && SEP=';'
B=build; mkdir -p $B/cls $B/sig $B/dex $B/assets; cp ../bin/classes.dex ../bin/libslugbridge.so NOTICE $B/assets/
( cd $B/sig; "$JAVA_HOME/bin/jar" xf "$(p "$BT/lib/apksigner.jar")" com/android/apksig )
"$JAVA_HOME/bin/jar" cf $B/apksig.jar -C $B/sig com/android/apksig
"$JAVA_HOME/bin/javac" -nowarn -encoding UTF-8 -source 8 -target 8 -bootclasspath "$(p "$AJ")$SEP$(p "$BT/core-lambda-stubs.jar")" -cp $B/apksig.jar -d $B/cls $(find src -name '*.java')
"$JAVA_HOME/bin/jar" cf $B/app.jar -C $B/cls .
"$JAVA_HOME/bin/java" -cp "$(p "$BT/lib/d8.jar")" com.android.tools.r8.D8 --release --min-api 26 --lib "$(p "$AJ")" --output $B/dex $B/app.jar $B/apksig.jar
"$BT/aapt2" compile -o $B/res.zip --dir res
"$BT/aapt2" link -o $B/raw.apk -I "$(p "$AJ")" --manifest AndroidManifest.xml -A $B/assets $B/res.zip
"$JAVA_HOME/bin/jar" uf0 $B/raw.apk -C $B/dex classes.dex
"$BT/zipalign" -f 4 $B/raw.apk $B/aligned.apk
"$JAVA_HOME/bin/java" -jar "$(p "$BT/lib/apksigner.jar")" sign --ks "$(p "$KEYSTORE")" --ks-pass env:KEYPASS --v4-signing-enabled false --out "$(p "$OUT")" $B/aligned.apk
echo "built $1"
