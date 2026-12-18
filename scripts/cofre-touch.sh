#!/usr/bin/env bash
# Build Cofre Touch (tools/cofre-touch): the client mod that turns a world tap into attack or use by what's under the
# crosshair. 26.x jars are unobfuscated, so plain javac against Mojang's client jar is enough (no Gradle, no mappings).
#   scripts/cofre-touch.sh [OUT.jar]     default .work/cofre-touch/cofre-touch.jar
# Compiles against Minecraft 26.2 only. Downloads are hash-checked and cached in .work/cofre-touch; the jar has fixed
# timestamps, so its hash is reproducible. :runtime packs the jar as assets/runtime/cofre-touch.jar.
# Ported from Cofre for iOS (scripts/cofre-touch.sh), without the Controlify (iOS SDL3) part.
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/.."; pwd)
SRC="$ROOT/tools/cofre-touch"
WORK="$ROOT/.work/cofre-touch"
OUT=${1:-$WORK/cofre-touch.jar}
# 26.2's version JSON hash, from Mojang's version_manifest_v2.json.
MC=26.2
MC_JSON_SHA1=e1727c77c55b6a2eba6017591e866a02f3f5cb8d
MIXIN=https://maven.fabricmc.net/net/fabricmc/sponge-mixin/0.17.5+mixin.0.8.7/sponge-mixin-0.17.5+mixin.0.8.7.jar
MIXIN_SHA256=03f0065023bfc3045d71bfb99872451d9ad5a0800a5a0dac34ab8c7d5c134f5d
# Libraries javac needs to read the Minecraft signatures the mod touches (compile-time only, never bundled).
LIBS="jspecify fastutil datafixerupper"

is25() { [[ -x "$1/bin/javac" ]] && "$1/bin/java" -version 2>&1 | grep -q 'version "25'; }
for home in "${JAVA_HOME:-/nonexistent}" "/Applications/Android Studio.app/Contents/jbr/Contents/Home" \
  /opt/homebrew/opt/openjdk@25/libexec/openjdk.jdk/Contents/Home; do
  if is25 "$home"; then JAVA_HOME=$home; break; fi
done
is25 "${JAVA_HOME:-}" || { echo "Cofre Touch needs JDK 25 (Android Studio's JBR, or brew install openjdk@25)" >&2; exit 2; }

# fetch URL FILE ALGO HASH: download once, verify every time.
fetch() {
  if [[ ! -f "$2" ]]; then curl -fsSL "$1" -o "$2.part" && mv "$2.part" "$2"; fi
  [[ "$(shasum -a "$3" "$2" | cut -d' ' -f1)" == "$4" ]] || { rm -f "$2"; echo "Hash mismatch: $1" >&2; exit 1; }
}
mkdir -p "$WORK"
SOURCES=()
while IFS= read -r f; do SOURCES+=("$f"); done < <(find "$SRC/src" -name '*.java' | sort)
fetch "$MIXIN" "$WORK/mixin.jar" 256 "$MIXIN_SHA256"
fetch "https://piston-meta.mojang.com/v1/packages/$MC_JSON_SHA1/$MC.json" "$WORK/$MC.json" 1 "$MC_JSON_SHA1"
read -r url csha < <(python3 -I -c 'import json,sys; c=json.load(open(sys.argv[1]))["downloads"]["client"]; print(c["url"], c["sha1"])' "$WORK/$MC.json")
fetch "$url" "$WORK/client-$MC.jar" 1 "$csha"
cp="$WORK/client-$MC.jar:$WORK/mixin.jar"
while read -r name lurl lsha; do
  fetch "$lurl" "$WORK/$name" 1 "$lsha"
  cp="$cp:$WORK/$name"
done < <(python3 -I -c 'import json,sys
for l in json.load(open(sys.argv[1]))["libraries"]:
    a = l.get("downloads", {}).get("artifact")
    if a and l["name"].split(":")[1] in sys.argv[2].split():
        print(a["path"].rsplit("/", 1)[1], a["url"], a["sha1"])' "$WORK/$MC.json" "$LIBS")
rm -rf "$WORK/classes"
"$JAVA_HOME/bin/javac" --release 21 -nowarn -proc:none -encoding UTF-8 -cp "$cp" -d "$WORK/classes" "${SOURCES[@]}"

mkdir -p "$(dirname "$OUT")"
python3 -I - "$OUT" "$WORK/classes" "$SRC/resources" "$ROOT/LICENSE" <<'PY'
import os, sys, zipfile
out, classes, resources, license = sys.argv[1:]
files = {"LICENSE_cofre_touch": license}
for base in (classes, resources):
    for d, _, names in os.walk(base):
        for n in names:
            if n != ".DS_Store":
                p = os.path.join(d, n)
                files[os.path.relpath(p, base)] = p
with zipfile.ZipFile(out + ".part", "w", zipfile.ZIP_DEFLATED) as z:
    for name in sorted(files):
        info = zipfile.ZipInfo(name, date_time=(1980, 2, 1, 0, 0, 0))
        info.compress_type, info.external_attr = zipfile.ZIP_DEFLATED, 0o644 << 16
        z.writestr(info, open(files[name], "rb").read())
os.replace(out + ".part", out)
PY
echo "Cofre Touch jar: $OUT $(shasum -a 256 "$OUT" | cut -d' ' -f1)"
