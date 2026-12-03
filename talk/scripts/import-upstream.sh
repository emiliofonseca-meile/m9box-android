#!/usr/bin/env bash
# M9: copies the talk-android v25.0.2 tree into talk/src/main, minus what Conversas must not carry.
# Usage: talk/scripts/import-upstream.sh <path to talk-android checkout at v25.0.2>
# Run it ONLY for the pristine import commit; every later change is a hand edit marked "M9:".
set -euo pipefail
UP="${1:?path to talk-android}"
HERE="$(cd "$(dirname "$0")/.." && pwd)"
SRC="$UP/app/src"
DST="$HERE/src/main"
mkdir -p "$DST"

# code + resources + generic flavor (no Play services, no MediaPipe: generic stubs)
rsync -a "$SRC/main/java/" "$DST/java/"
rsync -a "$SRC/generic/java/" "$DST/java/"
rsync -a "$SRC/main/AndroidManifest.xml" "$DST/AndroidManifest.xml"
rsync -a "$SRC/main/assets/" "$DST/assets/" \
  --exclude 'selfie_segmenter.tflite'   # background blur is out of scope (design section 8)

# res: only pt-BR, pt-PT, es and en (design section 6); no launcher mipmaps (brand); no sounds
# (tr110 is CC-BY-SA, Librem and next_voice_message are the Talk brand sounds); keep the blur shaders.
mkdir -p "$DST/res"
for d in "$SRC"/main/res/*/; do
  n="$(basename "$d")"
  case "$n" in
    values-ar|values-b+en+001|values-be|values-bg-rBG|values-ca|values-cs-rCZ|values-da|values-de|values-el|\
    values-es-rEC|values-et-rEE|values-eu|values-fa|values-fi-rFI|values-fr|values-ga|values-gl|values-hr|\
    values-hu-rHU|values-it|values-ja-rJP|values-ko|values-lo|values-lt-rLT|values-nb-rNO|values-nl|values-pl|\
    values-ru|values-sk-rSK|values-sl|values-sr|values-sv|values-sw|values-tr|values-ug|values-uk|\
    values-zh-rCN|values-zh-rHK|values-zh-rTW|mipmap-*) continue ;;
  esac
  rsync -a "$d" "$DST/res/$n/" --exclude '*.ogg'
done

# Room schemas: AutoMigration needs the exported json of every version
mkdir -p "$HERE/schemas"
rsync -a "$UP/app/schemas/" "$HERE/schemas/"
