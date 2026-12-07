#!/usr/bin/env bash
# LibreDWG'yi (GPLv3) statik derler. DWG -> DXF dönüşümü için kullanılır.
# Kullanım: scripts/build_libredwg.sh android <ABI> <NDK> <PREFIX>  |  linux - - <PREFIX>
set -euo pipefail
TARGET="$1"; ABI="$2"; NDK="$3"; PREFIX="$4"
VER=0.13.3
WORK="${DWG_WORK:-$PWD/.dwg-build}"
mkdir -p "$WORK"
if [ ! -d "$WORK/libredwg-$VER" ]; then
  curl -sL -o "$WORK/libredwg.tar.xz" "https://github.com/LibreDWG/libredwg/releases/download/$VER/libredwg-$VER.tar.xz"
  tar xf "$WORK/libredwg.tar.xz" -C "$WORK"
fi
SRC="$WORK/libredwg-$VER"
B="$WORK/build-$TARGET-$ABI"
rm -rf "$B"; cp -a "$SRC" "$B"
cd "$B"
OPTS=(--disable-shared --enable-static --disable-bindings --disable-python --enable-release --disable-werror --prefix="$PREFIX")
if [ "$TARGET" = "android" ]; then
  TC="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin"
  case "$ABI" in
    arm64-v8a) HOST=aarch64-linux-android ;;
    x86_64) HOST=x86_64-linux-android ;;
  esac
  export CC="$TC/${HOST}26-clang" AR="$TC/llvm-ar" RANLIB="$TC/llvm-ranlib" STRIP="$TC/llvm-strip"
  export CFLAGS="-O2 -fPIC -ffunction-sections -fdata-sections -w"
  ./configure --host="$HOST" "${OPTS[@]}"
elif [ "$TARGET" = "wasm" ]; then
  export CFLAGS="-O2 -w"
  emconfigure ./configure --host=wasm32-unknown-emscripten "${OPTS[@]}"
else
  export CFLAGS="-O2 -fPIC -w"
  ./configure "${OPTS[@]}"
fi
MAKE=make; [ "$TARGET" = "wasm" ] && MAKE="emmake make"
$MAKE -j"$(nproc)" -C src
$MAKE -C src install
mkdir -p "$PREFIX/include" && cp include/*.h "$PREFIX/include/"
mkdir -p "$PREFIX/include/private"
cp src/*.h "$PREFIX/include/private/"
cp src/config.h "$PREFIX/include/private/" 2>/dev/null || true
ls -la "$PREFIX/lib"
