#!/bin/bash
# Download the binary libraries build.sh expects in libs/.
# Run from ~/workspace/karaoke-apk (or the repo root):  ./fetch-libs.sh
# Needs internet. The libraries themselves are NOT committed to the repo.
# Layout reproduced: plain jars in libs/, and *-classes.jar extracted from
# each AAR into libs/extracted/ (exactly what build.sh puts on the classpath).
set -e
APP="$(cd "$(dirname "$0")" && pwd)"
cd "$APP"
mkdir -p libs/extracted
GM="https://dl.google.com/dl/android/maven2"
MC="https://repo1.maven.org/maven2"

dl() { # dl <url> <dest>
  echo "== $2"
  curl -fL --retry 2 -o "$2" "$1"
}

# --- ExoPlayer 2.19.1 AARs (Google Maven) ---
for mod in core common container dash database datasource decoder extractor hls; do
  aar="exoplayer-$mod-2.19.1.aar"
  dl "$GM/com/google/android/exoplayer/exoplayer-$mod/2.19.1/$aar" "libs/$aar"
  mkdir -p "libs/extracted/exoplayer-$mod-2.19.1"
  unzip -o -q "libs/$aar" classes.jar -d "libs/extracted/exoplayer-$mod-2.19.1"
  mv "libs/extracted/exoplayer-$mod-2.19.1/classes.jar" "libs/extracted/exoplayer-$mod-2.19.1-classes.jar"
done

# --- AndroidX core 1.8.0 AAR (Google Maven) ---
dl "$GM/androidx/core/core/1.8.0/core-1.8.0.aar" "libs/core-1.8.0.aar"
mkdir -p libs/extracted/core-1.8.0
unzip -o -q libs/core-1.8.0.aar classes.jar -d libs/extracted/core-1.8.0
mv libs/extracted/core-1.8.0/classes.jar libs/extracted/core-1.8.0-classes.jar

# --- WireGuard tunnel 1.0.20230706 AAR (Maven Central) — v1.0.51 WARP ---
# GoBackend (userspace wireguard-go) + Config/KeyPair (pure-Java X25519).
# Only the classes jar goes on the javac/d8 classpath; only the
# armeabi-v7a libwg-go.so is packed into the APK (the box is 32-bit).
# v1.0.51 REMOVED extension-okhttp: it crashed every video open via
# Guava SettableFuture (see MesuOkHttpDataSource) — do NOT re-add it.
aar="tunnel-1.0.20230706.aar"
dl "$MC/com/wireguard/android/tunnel/1.0.20230706/$aar" "libs/$aar"
mkdir -p "libs/extracted/tunnel-1.0.20230706"
unzip -o -q "libs/$aar" classes.jar -d "libs/extracted/tunnel-1.0.20230706"
mv "libs/extracted/tunnel-1.0.20230706/classes.jar" "libs/extracted/tunnel-1.0.20230706-classes.jar"
mkdir -p libs/wg-go/lib/armeabi-v7a
rm -rf libs/wg-go-tmp && mkdir -p libs/wg-go-tmp
unzip -o -q "libs/$aar" "jni/armeabi-v7a/libwg-go.so" -d libs/wg-go-tmp
mv libs/wg-go-tmp/jni/armeabi-v7a/libwg-go.so libs/wg-go/lib/armeabi-v7a/libwg-go.so
rm -rf libs/wg-go-tmp
# --- failureaccess 1.0.1 (Guava's missing half) — v1.0.51 safety net ---
# guava-31.1-android.jar does NOT contain
# com/google/common/util/concurrent/internal/InternalFutureFailureAccess
# (it lives in this separate artifact) — that is the other half of the
# v1.0.50 crash. The extension is gone, but this makes any remaining
# Guava future class resolvable. ~4 KB, ~10 methods.
dl "$MC/com/google/guava/failureaccess/1.0.1/failureaccess-1.0.1.jar" libs/failureaccess-1.0.1.jar

# --- OkHttp 4.9.3 + okio + Kotlin stdlib (Maven Central) ---
# v1.0.51: the shared Ipv4FirstDns client (YoutubeApi + MesuOkHttpDataSource +
# /stream proxy). The extension-okhttp 2.19.1 versions are gone with the
# extension — OkHttp stays because YoutubeApi + the custom DataSource use it.
dl "$MC/com/squareup/okhttp3/okhttp/4.9.3/okhttp-4.9.3.jar" libs/okhttp-4.9.3.jar
dl "$MC/com/squareup/okio/okio/2.10.0/okio-2.10.0.jar" libs/okio-2.10.0.jar
dl "$MC/org/jetbrains/kotlin/kotlin-stdlib/1.7.10/kotlin-stdlib-1.7.10.jar" libs/kotlin-stdlib-1.7.10.jar
dl "$MC/org/jetbrains/annotations/13.0/annotations-13.0.jar" libs/annotations-13.0.jar

# --- Plain jars (Maven Central) ---
dl "$MC/androidx/annotation/annotation/1.3.0/annotation-1.3.0.jar" libs/annotation-1.3.0.jar
dl "$MC/androidx/collection/collection/1.2.0/collection-1.2.0.jar" libs/collection-1.2.0.jar
dl "$MC/com/google/guava/guava/31.1-android/guava-31.1-android.jar" libs/guava-31.1-android.jar
dl "$MC/com/github/mwiede/jsch/0.2.9/jsch-0.2.9.jar" libs/jsch-0.2.9.jar
# ZXing is only used by the JVM QR round-trip test, not by the APK build.
dl "$MC/com/google/zxing/core/3.5.2/core-3.5.2.jar" libs/zxing-core-3.5.2.jar
# --- three.js 0.160.0 UMD (v1.0.64 VFX panel) — ban cuoi cung con
# build/three.min.js (deprecated tu r150, bo tu r161). Tai ve luc build,
# tools/gen_threejs.py nhung vao panel; panel khong bao gio load CDN
# luc chay (chay duoc ca khi chi co LAN). ---
dl "https://cdn.jsdelivr.net/npm/three@0.160.0/build/three.min.js" libs/three.min.js

echo "=== done: libs/ ready, run ./build.sh ==="
ls -la libs/ libs/extracted/ | head -40
