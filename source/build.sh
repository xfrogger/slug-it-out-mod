#!/bin/bash
# Rebuilds bin/classes.dex and bin/libslugbridge.so. Usage: ANDROID_HOME=... NDK=... JAVA_HOME=... source/build.sh (Git Bash, Linux or macOS)
set -e; cd "$(dirname "$0")"
BT=$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -1); AJ=$(ls -d "$ANDROID_HOME"/platforms/android-*/android.jar | sort -V | tail -1)
p(){ if command -v cygpath >/dev/null; then cygpath -m "$1"; else echo "$1"; fi; }
SEP=:; command -v cygpath >/dev/null && SEP=';'
B=build; rm -rf $B; mkdir -p $B/cls $B/stub ../bin
JC=("$JAVA_HOME/bin/javac" -nowarn -encoding UTF-8 -source 8 -target 8 -bootclasspath "$(p "$AJ")$SEP$(p "$BT/core-lambda-stubs.jar")")
"${JC[@]}" -d $B/stub $(find stub -name '*.java')
"${JC[@]}" -cp $B/stub -d $B/cls $(find src -name '*.java')
"$JAVA_HOME/bin/java" -cp "$(p "$BT/lib/d8.jar")" com.android.tools.r8.D8 --min-api 24 --lib "$(p "$AJ")" --output ../bin $(find $B/cls -name '*.class')
"$(ls "$NDK"/toolchains/llvm/prebuilt/*/bin/clang* | grep -E '/clang(\.exe)?$' | head -1)" --target=armv7a-linux-androideabi24 -shared -fPIC -O2 -Wall -Wno-incompatible-function-pointer-types \
 -Wl,-soname,libslugbridge.so -o ../bin/libslugbridge.so native/bridge.c -llog -landroid -lEGL -lGLESv2 -lm
rm -rf $B; echo "bin/ is up to date"
