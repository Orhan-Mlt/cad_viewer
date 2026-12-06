cmake_minimum_required(VERSION 3.18)
project(cadcore CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# OCCT_INCLUDE_DIR : OCCT başlık dosyaları
# OCCT_LIB_DIR     : libTK*.a / libTK*.so dosyaları
set(OCCT_INCLUDE_DIR "" CACHE PATH "OCCT include")
set(OCCT_LIB_DIR "" CACHE PATH "OCCT lib")
option(CADCORE_BUILD_CLI "Linux test aracı" OFF)

add_library(cadcore STATIC src/Document.cpp src/Dxf.cpp)
if(ANDROID)
  target_compile_options(cadcore PRIVATE -O2 -ffunction-sections -fdata-sections)
endif()
target_include_directories(cadcore PUBLIC include ${OCCT_INCLUDE_DIR})
set_target_properties(cadcore PROPERTIES POSITION_INDEPENDENT_CODE ON)

# OCCT kütüphaneleri (bağımlılık sırasına göre)
set(CADCORE_OCCT_LIBS
  TKDESTEP TKDE TKXCAF TKVCAF TKV3d TKService TKXSBase TKCAF TKLCAF TKCDF
  TKBO TKPrim TKMesh TKHLR TKShHealing TKTopAlgo TKGeomAlgo TKBRep TKGeomBase
  TKG3d TKG2d TKMath TKernel)

function(cadcore_link_occt target)
  set(_libs "")
  foreach(l ${CADCORE_OCCT_LIBS})
    find_library(_p_${l} NAMES ${l} PATHS ${OCCT_LIB_DIR} NO_DEFAULT_PATH NO_CMAKE_FIND_ROOT_PATH)
    if(_p_${l})
      list(APPEND _libs ${_p_${l}})
    endif()
  endforeach()
  if(CMAKE_SYSTEM_NAME STREQUAL "Linux" OR ANDROID)
    target_link_libraries(${target} PRIVATE -Wl,--start-group ${_libs} -Wl,--end-group)
  else()
    target_link_libraries(${target} PRIVATE ${_libs})
  endif()
endfunction()

if(CADCORE_BUILD_CLI)
  add_executable(cadcore_cli tests/cadcore_cli.cpp)
  target_link_libraries(cadcore_cli PRIVATE cadcore pthread dl)
  cadcore_link_occt(cadcore_cli)
  set_target_properties(cadcore_cli PROPERTIES BUILD_RPATH ${OCCT_LIB_DIR})
endif()
