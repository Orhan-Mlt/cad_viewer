cmake_minimum_required(VERSION 3.18)
project(cadcore C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# OCCT_INCLUDE_DIR : OCCT başlık dosyaları
# OCCT_LIB_DIR     : libTK*.a / libTK*.so dosyaları
set(OCCT_INCLUDE_DIR "" CACHE PATH "OCCT include")
set(OCCT_LIB_DIR "" CACHE PATH "OCCT lib")
option(CADCORE_BUILD_CLI "Linux test aracı" OFF)

add_library(cadcore STATIC src/Document.cpp src/Dxf.cpp src/Cache.cpp)
if(ANDROID)
  target_compile_options(cadcore PRIVATE -O2 -ffunction-sections -fdata-sections)
endif()
if(EMSCRIPTEN)
  target_compile_options(cadcore PRIVATE -O2 -fwasm-exceptions -sSUPPORT_LONGJMP=wasm)
endif()
target_include_directories(cadcore PUBLIC include ${OCCT_INCLUDE_DIR})
set_target_properties(cadcore PROPERTIES POSITION_INDEPENDENT_CODE ON)

# İsteğe bağlı DWG desteği (LibreDWG, GPLv3)
set(LIBREDWG_PREFIX "" CACHE PATH "LibreDWG kurulum dizini")
if(LIBREDWG_PREFIX AND EXISTS "${LIBREDWG_PREFIX}/lib/libredwg.a")
  message(STATUS "DWG desteği açık: ${LIBREDWG_PREFIX}")
  target_sources(cadcore PRIVATE src/DwgConvert.c)
  set_source_files_properties(src/DwgConvert.c PROPERTIES COMPILE_FLAGS "-w")
  target_include_directories(cadcore PRIVATE "${LIBREDWG_PREFIX}/include" "${LIBREDWG_PREFIX}/include/private")
  target_compile_definitions(cadcore PRIVATE CADCORE_HAVE_DWG=1)
  target_link_libraries(cadcore PUBLIC "${LIBREDWG_PREFIX}/lib/libredwg.a" m)
else()
  message(STATUS "DWG desteği kapalı")
endif()

# OCCT kütüphaneleri (bağımlılık sırasına göre). Liste fonksiyonun içinde: üst dizinden çağrılınca da görünür.
function(cadcore_link_occt target)
  set(_names
    TKDESTEP TKDE TKBinXCAF TKBin TKBinL TKXCAF TKVCAF TKV3d TKService TKXSBase TKCAF TKLCAF TKCDF
    TKBO TKPrim TKMesh TKHLR TKShHealing TKTopAlgo TKGeomAlgo TKBRep TKGeomBase
    TKG3d TKG2d TKMath TKernel)
  set(_libs "")
  foreach(l ${_names})
    if(EXISTS "${OCCT_LIB_DIR}/lib${l}.a")
      list(APPEND _libs "${OCCT_LIB_DIR}/lib${l}.a")
    elseif(EXISTS "${OCCT_LIB_DIR}/lib${l}.so")
      list(APPEND _libs "${OCCT_LIB_DIR}/lib${l}.so")
    endif()
  endforeach()
  list(LENGTH _libs _n)
  message(STATUS "OCCT kütüphane sayısı: ${_n} (${OCCT_LIB_DIR})")
  if(_n EQUAL 0)
    message(FATAL_ERROR "OCCT kütüphaneleri bulunamadı: ${OCCT_LIB_DIR}")
  endif()
  target_link_libraries(${target} PRIVATE -Wl,--start-group ${_libs} -Wl,--end-group)
endfunction()

if(CADCORE_BUILD_CLI)
  add_executable(cadcore_cli tests/cadcore_cli.cpp)
  target_link_libraries(cadcore_cli PRIVATE cadcore pthread dl)
  cadcore_link_occt(cadcore_cli)
  set_target_properties(cadcore_cli PROPERTIES BUILD_RPATH ${OCCT_LIB_DIR})
endif()
