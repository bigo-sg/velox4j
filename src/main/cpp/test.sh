#!/bin/bash

set -e
set -o pipefail
set -u

BASE_DIR=$(dirname "$0")
NUM_THREADS=$(nproc)
SOURCE_DIR=$BASE_DIR
BUILD_DIR=$BASE_DIR/build
BUILD_TEST_DIR=$BUILD_DIR/test

# Build C++ so libraries.
CMAKE_ARGS=()
if [[ -n "${VELOX4J_VELOX_SOURCE_DIR:-}" ]]
then
  CMAKE_ARGS+=("-DVELOX4J_VELOX_SOURCE_DIR=$VELOX4J_VELOX_SOURCE_DIR")
fi
cmake \
  -DCMAKE_BUILD_TYPE=Release \
  -DCMAKE_INSTALL_PREFIX=/usr/local \
  -DCMAKE_PREFIX_PATH=/usr/local \
  -DBoost_DIR=/usr/local/lib/cmake/Boost-1.84.0 \
  -DVELOX4J_ENABLE_CCACHE=ON \
  -DVELOX4J_BUILD_TESTING=ON \
  -DVELOX_BUILD_TESTING=OFF \
  -DVELOX_BUILD_TEST_UTILS=ON \
  -DRocksDB_SOURCE=BUNDLED \
  -DWITH_TOOLS=OFF \
  -DPORTABLE=ON \
  -DWITH_GFLAGS=OFF \
  "${CMAKE_ARGS[@]}" \
  -S "$SOURCE_DIR" -B "$BUILD_DIR"
cmake --build "$BUILD_DIR" \
  --target velox4j_query_serde_test velox4j_query_test \
           velox4j_count_flink_registration_test \
           velox4j_stateful_blocking_test velox4j_blocking_queue_test \
           velox4j_presto_frame_test \
  -j "$NUM_THREADS"

# Run tests.
cd "$BUILD_TEST_DIR"
ctest -V
