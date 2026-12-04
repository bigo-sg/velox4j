cmake_minimum_required(VERSION 3.28)
project(velox4jcpp)

# Arrow's external build installs into lib, so keep Velox's imported Arrow
# library path there even on systems whose default libdir is multiarch.
set(CMAKE_INSTALL_LIBDIR
    lib
    CACHE PATH "Library installation directory")

# Include CPM.cmake.
include(cmake/CPM.cmake)

# Preconditions.
if(NOT UNIX)
  message(
    FATAL_ERROR
      "The project velox4j-cpp only supports UNIX-based systems at the moment.")
endif()

# Compile options.
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED TRUE)
set(CMAKE_CXX_EXTENSIONS ON)
set(CMAKE_POSITION_INDEPENDENT_CODE TRUE)

# Velox4J option definitions.
option(VELOX4J_ENABLE_CCACHE "Use ccache if installed." ON)
option(VELOX4J_BUILD_TESTING "Build Velox4J tests." ON)

# Velox4J non-bool option definitions.
set(VELOX4J_VELOX_SOURCE_DIR
    ""
    CACHE
      STRING
      "Optional local Velox source directory used instead of fetching Velox.")
set(VELOX4J_INSTALL_DESTINATION
    "lib"
    CACHE
      STRING
      "The directory Velox4J's libraries are installed. This is relative to the value of CMAKE_INSTALL_PREFIX."
)

# Setup JNI.
find_package(Java REQUIRED)
find_package(JNI REQUIRED)
if(JNI_FOUND)
  message(STATUS "JNI_INCLUDE_DIRS=${JNI_INCLUDE_DIRS}")
  message(STATUS "JNI_LIBRARIES=${JNI_LIBRARIES}")
endif()
include(UseJava)

# Set Velox options.
set(VELOX_DEPENDENCY_SOURCE AUTO)
set(folly_SOURCE AUTO) # Use system folly from velox-deps image.
set(VELOX_ENABLE_CCACHE ON)
set(VELOX_MONO_LIBRARY ON)
set(VELOX_BUILD_SHARED ON)
set(VELOX_BUILD_STATIC OFF)
set(VELOX_ENABLE_ARROW ON)
set(VELOX_ENABLE_KAFKA_CONNECTOR ON)
set(CPPKAFKA_DISABLE_TESTS ON)
set(CPPKAFKA_DISABLE_EXAMPLES ON)
set(VELOX_ENABLE_HDFS ON)
include_directories("${CMAKE_CURRENT_BINARY_DIR}/_deps/rocksdb-src/include")
if(NOT VELOX4J_BUILD_TESTING)
  set(VELOX_BUILD_TESTING OFF)
endif()
if(NOT VELOX4J_ENABLE_CCACHE)
  set(VELOX_ENABLE_CCACHE OFF)
endif()

# Import Velox.
set(VELOX_PATCH_DIR ${CMAKE_CURRENT_LIST_DIR}/cmake/patches/velox)
list(PREPEND CMAKE_MODULE_PATH
     ${CMAKE_CURRENT_LIST_DIR}/cmake/resolve_dependency_modules)
set(VELOX_REF_FILE ${CMAKE_CURRENT_LIST_DIR}/velox-ref.txt)
set(VELOX_REF_HASH_FILE ${CMAKE_CURRENT_LIST_DIR}/velox-ref-hash.txt)
# Dev pin: point at the velox PR fork during development; revert to
# bigo-sg/velox once velox#103 lands (same pattern as gluten #13670).
set(VELOX_REPO AnissaLiu/velox)
file(STRINGS ${VELOX_REF_FILE} VELOX_REF)
file(STRINGS ${VELOX_REF_HASH_FILE} VELOX_SOURCE_URL_MD5)
if(VELOX4J_VELOX_SOURCE_DIR)
  cpmaddpackage(NAME velox SOURCE_DIR ${VELOX4J_VELOX_SOURCE_DIR})
else()
  # Dev pin (revert with VELOX_REPO above once velox#103 lands).
  set(VELOX_SOURCE_URL "https://github.com/AnissaLiu/velox.git")
  cpmaddpackage(
    NAME
    velox
    GIT_REPOSITORY
    ${VELOX_SOURCE_URL}
    GIT_TAG
    ${VELOX_REF})
endif()
if(TARGET gflags::gflags)
  set(GFLAGS_LINK_LIBRARY gflags::gflags)
else()
  find_library(GFLAGS_LINK_LIBRARY gflags REQUIRED)
endif()
if(TARGET gflags::gflags_shared)
  get_target_property(GFLAGS_SHARED_LIBRARY gflags::gflags_shared
                      IMPORTED_LOCATION_RELEASE)
endif()
if(NOT GFLAGS_SHARED_LIBRARY AND IS_ABSOLUTE "${GFLAGS_LINK_LIBRARY}")
  set(GFLAGS_SHARED_LIBRARY ${GFLAGS_LINK_LIBRARY})
endif()
if(GFLAGS_SHARED_LIBRARY)
  set(GFLAGS_LINK_COMPAT_DIR ${CMAKE_CURRENT_BINARY_DIR}/gflags-link-compat)
  file(MAKE_DIRECTORY ${GFLAGS_LINK_COMPAT_DIR})
  file(CREATE_LINK ${GFLAGS_SHARED_LIBRARY}
       ${GFLAGS_LINK_COMPAT_DIR}/libgflags_shared.so SYMBOLIC)
  link_directories(${GFLAGS_LINK_COMPAT_DIR})
endif()
foreach(ROCKSDB_TARGET rocksdb rocksdb-shared RocksDB::rocksdb
                       RocksDB::rocksdb-shared)
  if(TARGET ${ROCKSDB_TARGET})
    foreach(ROCKSDB_LINK_PROPERTY INTERFACE_LINK_LIBRARIES
                                  IMPORTED_LINK_DEPENDENT_LIBRARIES_RELEASE)
      get_target_property(ROCKSDB_LINK_LIBRARIES ${ROCKSDB_TARGET}
                          ${ROCKSDB_LINK_PROPERTY})
      if(ROCKSDB_LINK_LIBRARIES)
        string(REPLACE "gflags_shared" "${GFLAGS_LINK_LIBRARY}"
                       ROCKSDB_LINK_LIBRARIES "${ROCKSDB_LINK_LIBRARIES}")
        set_target_properties(
          ${ROCKSDB_TARGET} PROPERTIES ${ROCKSDB_LINK_PROPERTY}
                                       "${ROCKSDB_LINK_LIBRARIES}")
      endif()
    endforeach()
  endif()
endforeach()

# Import JniHelpers.
set(JNI_HELPERS_REPO zhztheplayer/JniHelpersCpp)
set(JNI_HELPERS_REF 7c58a9a24c87758fe94f33bec6a4463971af1e23)
set(JNI_HELPERS_SOURCE_URL_MD5 3f168384670e0f21a2e2281f91cfb2e1)
set(JNI_HELPERS_SOURCE_URL
    "https://github.com/${JNI_HELPERS_REPO}/archive/${JNI_HELPERS_REF}.zip")
cpmaddpackage(
  NAME
  JniHelpersLib
  URL
  ${JNI_HELPERS_SOURCE_URL}
  URL_HASH
  MD5=${JNI_HELPERS_SOURCE_URL_MD5})
target_link_libraries(
  JniHelpers
  PRIVATE JNI::JNI)

# Add aarch64 assembly sources for folly
if(CMAKE_SYSTEM_PROCESSOR MATCHES "aarch64|ARM64")
  file(GLOB FOLLY_AARCH64_ASM_SOURCES
       "${folly_SOURCE_DIR}/folly/external/aor/*.S")
  if(FOLLY_AARCH64_ASM_SOURCES)
    set_source_files_properties(${FOLLY_AARCH64_ASM_SOURCES} PROPERTIES LANGUAGE
                                                                        C)
    target_sources(folly PRIVATE ${FOLLY_AARCH64_ASM_SOURCES})
  endif()
endif()

# Directories of Velox4J.
set(VELOX4J_SOURCE_DIR ${CMAKE_CURRENT_LIST_DIR}/main)
set(VELOX4J_TEST_DIR ${CMAKE_CURRENT_LIST_DIR}/test)

# Setup compiler launcher to ccache if using similar code with Velox.
if(VELOX4J_ENABLE_CCACHE
   AND NOT CMAKE_C_COMPILER_LAUNCHER
   AND NOT CMAKE_CXX_COMPILER_LAUNCHER)
  find_program(CCACHE_FOUND ccache)
  if(CCACHE_FOUND)
    message(STATUS "Using ccache: ${CCACHE_FOUND}")
    set(CMAKE_C_COMPILER_LAUNCHER ${CCACHE_FOUND})
    set(CMAKE_CXX_COMPILER_LAUNCHER ${CCACHE_FOUND})
    # keep comments as they might matter to the compiler
    set(ENV{CCACHE_COMMENTS} "1")
  endif()
endif()

# Setup compiler flags using Velox's provided script.
execute_process(
  COMMAND
    bash -c
    "( source ${velox_SOURCE_DIR}/scripts/setup-helper-functions.sh && echo -n $(get_cxx_flags $ENV{CPU_TARGET}))"
  OUTPUT_VARIABLE SCRIPT_CXX_FLAGS
  RESULT_VARIABLE COMMAND_STATUS)
if(COMMAND_STATUS EQUAL "1")
  message(FATAL_ERROR "Unable to determine compiler flags!")
endif()
message("Setting CMAKE_CXX_FLAGS=${SCRIPT_CXX_FLAGS}")
set(CMAKE_CXX_FLAGS "${CMAKE_CXX_FLAGS} ${SCRIPT_CXX_FLAGS}")

# Continue to build.
add_subdirectory(main)
if(VELOX4J_BUILD_TESTING)
  add_subdirectory(test)
endif()
