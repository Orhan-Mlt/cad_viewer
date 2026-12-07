# Web (WebAssembly) çekirdeği: emcmake cmake -S web/native -B build-wasm -DOCCT_ROOT=... [-DDWG_ROOT=...]
cmake_minimum_required(VERSION 3.18)
project(cadcore_web C CXX)
set(CMAKE_CXX_STANDARD 17)

file(GLOB_RECURSE _kernel "${OCCT_ROOT}/*libTKernel.a")
list(GET _kernel 0 _k0)
get_filename_component(_libdir "${_k0}" DIRECTORY)
file(GLOB_RECURSE _stdhdr "${OCCT_ROOT}/*Standard.hxx")
list(GET _stdhdr 0 _h0)
get_filename_component(_incdir "${_h0}" DIRECTORY)
set(OCCT_LIB_DIR "${_libdir}" CACHE PATH "" FORCE)
set(OCCT_INCLUDE_DIR "${_incdir}" CACHE PATH "" FORCE)
if(DWG_ROOT AND EXISTS "${DWG_ROOT}/lib/libredwg.a")
  set(LIBREDWG_PREFIX "${DWG_ROOT}" CACHE PATH "" FORCE)
endif()

add_subdirectory("${CMAKE_CURRENT_SOURCE_DIR}/../../core" "${CMAKE_BINARY_DIR}/cadcore")

add_executable(cadweb bindings.cpp)
set_target_properties(cadweb PROPERTIES OUTPUT_NAME cadcore)
target_compile_options(cadweb PRIVATE -O2 -fwasm-exceptions -sSUPPORT_LONGJMP=wasm)
target_link_libraries(cadweb PRIVATE cadcore)
cadcore_link_occt(cadweb)
set(LINK_OPT "-O2" CACHE STRING "bağlama optimizasyon düzeyi")
target_link_options(cadweb PRIVATE
  ${LINK_OPT} -fwasm-exceptions -sSUPPORT_LONGJMP=wasm
  -sMODULARIZE=1 -sEXPORT_NAME=CadCore -sENVIRONMENT=worker
  -sALLOW_MEMORY_GROWTH=1 -sINITIAL_MEMORY=64MB -sMAXIMUM_MEMORY=4GB
  -sSTACK_SIZE=8MB -sWASM_BIGINT=1
  "-sEXPORTED_FUNCTIONS=['_malloc','_free']"
  "-sEXPORTED_RUNTIME_METHODS=['FS','UTF8ToString','stringToUTF8','lengthBytesUTF8','HEAPU8','HEAPF32','HEAPF64','HEAP32']")
