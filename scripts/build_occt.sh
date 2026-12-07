#!/usr/bin/env bash
# OCCT (Open CASCADE) kütüphanesini statik olarak derler.
# Kullanım:
#   scripts/build_occt.sh android <ABI> <NDK_DIR> <INSTALL_DIR>
#   scripts/build_occt.sh linux   -     -         <INSTALL_DIR>
# Sadece uygulamanın ihtiyaç duyduğu toolkit'ler derlenir (bağımlılıklar otomatik çözülür).
set -euo pipefail

TARGET="$1"; ABI="$2"; NDK="$3"; PREFIX="$4"
OCCT_TAG="V7_8_1"
WORK="${OCCT_WORK:-$PWD/.occt-build}"
mkdir -p "$WORK"

if [ ! -d "$WORK/src/.git" ]; then
  git clone --depth 1 --branch "$OCCT_TAG" https://github.com/Open-Cascade-SAS/OCCT "$WORK/src"
fi

BUILD="$WORK/build-$TARGET-$ABI"
rm -rf "$BUILD"; mkdir -p "$BUILD"

COMMON=(
  -G Ninja
  -DCMAKE_BUILD_TYPE=Release
  -DBUILD_LIBRARY_TYPE=Static
  -DBUILD_MODULE_FoundationClasses=OFF
  -DBUILD_MODULE_ModelingData=OFF
  -DBUILD_MODULE_ModelingAlgorithms=OFF
  -DBUILD_MODULE_Visualization=OFF
  -DBUILD_MODULE_ApplicationFramework=OFF
  -DBUILD_MODULE_DataExchange=OFF
  -DBUILD_MODULE_Draw=OFF
  -DBUILD_MODULE_DETools=OFF
  "-DBUILD_ADDITIONAL_TOOLKITS=TKDESTEP;TKXCAF;TKBinXCAF;TKMesh;TKBO;TKPrim;TKShHealing;TKGeomAlgo;TKTopAlgo"
  -DUSE_FREETYPE=OFF -DUSE_OPENGL=OFF -DUSE_GLES2=OFF -DUSE_XLIB=OFF -DUSE_TK=OFF
  -DUSE_FREEIMAGE=OFF -DUSE_RAPIDJSON=OFF -DUSE_DRACO=OFF -DUSE_TBB=OFF -DUSE_VTK=OFF
  -DUSE_OPENVR=OFF -DUSE_FFMPEG=OFF
  -DBUILD_DOC_Overview=OFF -DBUILD_SAMPLES_QT=OFF
  -DINSTALL_DIR="$PREFIX"
  -DCMAKE_POLICY_VERSION_MINIMUM=3.5
  "-DCMAKE_CXX_FLAGS=-ffunction-sections -fdata-sections -w"
  "-DCMAKE_C_FLAGS=-ffunction-sections -fdata-sections -w"
)

if [ "$TARGET" = "android" ]; then
  cmake -S "$WORK/src" -B "$BUILD" "${COMMON[@]}" \
    -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI="$ABI" -DANDROID_PLATFORM=android-26 -DANDROID_STL=c++_static
elif [ "$TARGET" = "wasm" ]; then
  emcmake cmake -S "$WORK/src" -B "$BUILD" "${COMMON[@]}" \
    "-DCMAKE_CXX_FLAGS=-fwasm-exceptions -ffunction-sections -fdata-sections -w -UOCC_CONVERT_SIGNALS" \
    "-DCMAKE_C_FLAGS=-ffunction-sections -fdata-sections -w"
else
  cmake -S "$WORK/src" -B "$BUILD" "${COMMON[@]}" -DCMAKE_POSITION_INDEPENDENT_CODE=ON
fi

cmake --build "$BUILD" -j "$(nproc)"
cmake --install "$BUILD"
echo "OCCT kuruldu: $PREFIX"
find "$PREFIX" -name "libTK*.a" | head -40
