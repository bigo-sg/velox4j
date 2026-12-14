#!/bin/bash

set -e
set -o pipefail
set -u

BASE_DIR=$(dirname "$0")
NUM_THREADS=${VELOX4J_BUILD_JOBS:-$(nproc)}
SOURCE_DIR=$BASE_DIR
BUILD_DIR=$BASE_DIR/build
INSTALL_DESTINATION=$BUILD_DIR/dist/lib
VELOX4J_LIB_NAME=libvelox4j.so

# Build C++ so libraries.
CMAKE_ARGS=(
  -DCMAKE_BUILD_TYPE=Release
  # FRocksDB otherwise changes the default install prefix to /usr.
  -DCMAKE_INSTALL_PREFIX=/usr/local
  -DCMAKE_PREFIX_PATH=/usr/local
  -DBoost_DIR=/usr/local/lib/cmake/Boost-1.84.0
  -DVELOX4J_ENABLE_CCACHE=ON
  -DVELOX4J_BUILD_TESTING=OFF
  -DRocksDB_SOURCE=BUNDLED
  -DPORTABLE=ON
  # FRocksDB cannot export Velox's gflags target in its install rules.
  -DWITH_GFLAGS=OFF
  -DVELOX4J_INSTALL_DESTINATION="$INSTALL_DESTINATION"
)
if [[ -n "${VELOX4J_VELOX_SOURCE_DIR:-}" ]]
then
  CMAKE_ARGS+=("-DVELOX4J_VELOX_SOURCE_DIR=$VELOX4J_VELOX_SOURCE_DIR")
fi
cmake "${CMAKE_ARGS[@]}" -S "$SOURCE_DIR" -B "$BUILD_DIR"
cmake --build "$BUILD_DIR" --target velox4j_shared -j "$NUM_THREADS"
cmake --install "$BUILD_DIR" --component velox4j

# Do a check to exclude the case that CMake installation incorrectly installed symbolic links.
for file in "$INSTALL_DESTINATION"/*
do
  if [ -L "$file" ]
  then
    echo "CMake installation just created a symbolic link $file in the installation directory, this is not expected, aborting..."
    exit 1
  fi
done

# Force '$ORIGIN' runpaths for all so libraries to make the build portable.
# libvelox.so is too large for patchelf 0.10 to rewrite, so update its
# existing RUNPATH in place with chrpath.
# 1. Remove any already set RUNPATH sections from the other libraries.
for file in "$INSTALL_DESTINATION"/*
do
  if [ "$file" = "$INSTALL_DESTINATION/libvelox.so" ]
  then
    continue
  fi
  echo "Removing RUNPATH on file: $file ..."
  patchelf --remove-rpath "$file"
done

# 2. Set RUNPATH to '$ORIGIN'.
for file in "$INSTALL_DESTINATION"/*
do
  echo "Adding RUNPATH on file: $file ..."
  if [ "$file" = "$INSTALL_DESTINATION/libvelox.so" ]
  then
    chrpath -r '$ORIGIN' "$file"
  else
    patchelf --set-rpath '$ORIGIN' "$file"
  fi
done

# 3. Print new ELF headers.
for file in "$INSTALL_DESTINATION"/*
do
  echo "Checking ELF header on file: $file ..."
  readelf -d "$file"
done

# Do final checks.
# 1. Check ldd result.
echo "Checking ldd result of libvelox4j.so: "
ldd "$INSTALL_DESTINATION/$VELOX4J_LIB_NAME"

# 2. Check ld result.
echo "Checking ld result of libvelox4j.so: "
ld "$INSTALL_DESTINATION/$VELOX4J_LIB_NAME" -o "$BUILD_DIR/ld-check.out"

# Finished.
echo "Successfully built velox4j-cpp."
