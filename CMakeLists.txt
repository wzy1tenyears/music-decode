cmake_minimum_required(VERSION 3.14)

project(music_decode LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

find_package(ZLIB)
find_package(TagLib REQUIRED)

if(MSVC)
  add_compile_options("$<$<CXX_COMPILER_ID:MSVC>:/utf-8>")
endif()

FILE(GLOB COMMON_HEADERS src/include/*.h)
FILE(GLOB COMMON_SOURCES src/ncmcrypt.cpp src/utils/*.cpp)
FILE(GLOB DECODER_SOURCES src/decoders/*.cpp)
FILE(GLOB XZ_SOURCES src/third_party/xz/*.c)
FILE(GLOB EXECUTABLE_SOURCES src/main.cpp)
FILE(GLOB WIN_SOURCES src/platform/win32_init.cpp)

if(WIN32)
  set(KGM_MASK_PATH "${CMAKE_CURRENT_SOURCE_DIR}/assets/kgm.mask")
  set(KGG_HELPER_PATH "${CMAKE_CURRENT_SOURCE_DIR}/assets/kgg-helper.exe")
  configure_file(
    src/platform/music_decode_resources.rc.in
    ${CMAKE_CURRENT_BINARY_DIR}/music_decode_resources.rc
    @ONLY
  )

  # windows executable
  add_executable(music_decode
    ${COMMON_HEADERS}
    ${COMMON_SOURCES}
    ${DECODER_SOURCES}
    ${XZ_SOURCES}
    ${EXECUTABLE_SOURCES}
    ${WIN_SOURCES}
    ${CMAKE_CURRENT_BINARY_DIR}/music_decode_resources.rc
  )

  # msvc 需要额外调整编译选项
  if(MSVC)
    # 强制所有配置（Debug/Release 等）使用静态 C 运行时库
    foreach(flag_var
      CMAKE_CXX_FLAGS
      CMAKE_C_FLAGS
      CMAKE_CXX_FLAGS_DEBUG
      CMAKE_CXX_FLAGS_RELEASE
    )
      if(${flag_var})
        string(REPLACE "/MD" "/MT" ${flag_var} "${${flag_var}}")
      endif()
    endforeach()
  endif()

else()
  # linux / macOS executable
  add_executable(music_decode
    ${COMMON_HEADERS}
    ${COMMON_SOURCES}
    ${DECODER_SOURCES}
    ${EXECUTABLE_SOURCES}
  )
endif()

# all executable target
target_include_directories(music_decode PRIVATE src/include)
target_include_directories(music_decode PRIVATE src/third_party/xz)

# executable link to taglib
target_link_libraries(music_decode TagLib::tag)

include(GNUInstallDirs)

if(WIN32)
  install(TARGETS music_decode
    BUNDLE DESTINATION .
    RUNTIME DESTINATION ${CMAKE_INSTALL_BINDIR}
  )
else()
  install(TARGETS music_decode
    BUNDLE DESTINATION .
    RUNTIME DESTINATION ${CMAKE_INSTALL_BINDIR}
  )
endif()
