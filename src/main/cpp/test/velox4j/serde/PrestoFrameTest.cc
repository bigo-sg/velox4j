/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

#include "velox4j/serde/PrestoFrame.h"
#include <gtest/gtest.h>
#include <velox/vector/tests/utils/VectorTestBase.h>
#include <cstring>
#include "velox/common/base/tests/GTestUtils.h"
#include "velox4j/test/Init.h"

namespace velox4j {
using namespace facebook::velox;
using namespace facebook::velox::test;

class PrestoFrameTest : public testing::Test, public test::VectorTestBase {
 protected:
  static void SetUpTestCase() {
    testingEnsureInitializedForSpark();
  }

  // Native counterpart of the Java-side round-trip tests: the comparison is
  // velox's own recursive value equality, not a string dump after an Arrow
  // conversion.
  VectorPtr roundTripOnce(const VectorPtr& vector) {
    std::string out;
    serde::writePrestoFrame(vector, out);
    auto decoded = serde::decodePrestoFrames(out, pool());
    EXPECT_EQ(1, decoded.size());
    return decoded.size() == 1 ? decoded[0] : nullptr;
  }

  void testRoundTrip(const VectorPtr& vector) {
    assertEqualVectors(vector, roundTripOnce(vector));
  }

  // Shuffle-edge-shaped row: flat, nullable, dictionary-encoded (random
  // index stream) and constant columns in one row vector.
  RowVectorPtr makeShuffleRow(vector_size_t rows) {
    constexpr vector_size_t kDictCardinality = 8;
    auto baseVarchar = makeFlatVector<std::string>(
        {"red",
         "blue",
         "green",
         "yellow",
         "purple",
         "orange",
         "white",
         "black"});
    auto dictVarchar = BaseVector::wrapInDictionary(
        nullptr,
        makeIndices(
            rows,
            [](auto row) { return (row * 7 + row / 3) % kDictCardinality; }),
        rows,
        baseVarchar);
    auto dictInt = BaseVector::wrapInDictionary(
        nullptr,
        makeIndices(
            rows,
            [](auto row) { return (row * 5 + row / 7) % kDictCardinality; }),
        rows,
        makeFlatVector<int32_t>({0, 1, 2, 3, 4, 5, 6, 7}));

    std::vector<std::string> flatVarchar;
    for (vector_size_t i = 0; i < rows; i++) {
      flatVarchar.push_back("row_" + std::to_string(i));
    }

    std::vector<VectorPtr> children = {
        makeFlatVector<int64_t>(rows, [](auto row) { return row * 31 + 7; }),
        makeFlatVector<double>(
            rows,
            [](auto row) { return row * 0.25; },
            [](auto row) { return row % 9 == 0; }),
        makeFlatVector<std::string>(flatVarchar),
        dictInt,
        dictVarchar,
        BaseVector::createConstant(BIGINT(), int64_t{123}, rows, pool()),
    };
    return makeRowVector(children);
  }
};

TEST_F(PrestoFrameTest, roundTripRowVector) {
  testRoundTrip(makeShuffleRow(64));
  testRoundTrip(makeShuffleRow(1'000));
}

// The batch serializer keeps the input encodings where the format has
// something to gain: variable-width dictionaries (varchar) and constants are
// rebuilt as such on the read side. Dictionaries over small fixed-width
// types (e.g. int32, where a dictionary index is as wide as the value) are
// flattened by design. The Java-side equality tests cannot see any of this
// (the Arrow conversion may flatten dictionaries before comparing).
TEST_F(PrestoFrameTest, roundTripPreservesEncodings) {
  auto row = makeShuffleRow(64);
  auto decoded = roundTripOnce(row);
  ASSERT_NE(nullptr, decoded);
  const auto& decodedRow = decoded->as<RowVector>();
  ASSERT_EQ(
      VectorEncoding::Simple::DICTIONARY, decodedRow->childAt(4)->encoding());
  ASSERT_EQ(
      VectorEncoding::Simple::CONSTANT, decodedRow->childAt(5)->encoding());
}

// Non-row top-level vectors ride in a single-column wrapper row; the read
// side must unwrap them back to the original type and encoding.
TEST_F(PrestoFrameTest, roundTripNonRowVector) {
  testRoundTrip(makeFlatVector<int32_t>({1, 2, 3, 4, 5}));
  testRoundTrip(BaseVector::wrapInDictionary(
      nullptr,
      makeIndices(16, [](auto row) { return (row * 3 + 1) % 4; }),
      16,
      makeFlatVector<std::string>({"a", "bb", "ccc", "dddd"})));
  testRoundTrip(makeNullableFlatVector<bool>(
      {true, std::nullopt, false, true, std::nullopt}));
}

// useLosslessTimestamp on both sides: sub-millisecond nanos must survive,
// including through the wrapper row for the non-row top-level vector.
TEST_F(PrestoFrameTest, roundTripTimestampNanos) {
  testRoundTrip(makeNullableFlatVector<Timestamp>(
      {Timestamp{1, 123'456'789},
       std::nullopt,
       Timestamp{-1, 987'654'321},
       Timestamp{0, 999'999'999}}));
  testRoundTrip(makeRowVector(std::vector<VectorPtr>{
      makeNullableFlatVector<Timestamp>(
          {Timestamp{12, 17'123'456},
           Timestamp{-1, 17'123'456},
           Timestamp{0, 17'123'456}}),
  }));
}

TEST_F(PrestoFrameTest, roundTripMultipleFrames) {
  auto first = makeShuffleRow(32);
  auto second = makeRowVector(std::vector<VectorPtr>{
      makeNullableFlatVector<int32_t>({1, std::nullopt, 3}),
      makeFlatVector<std::string>({"x", "y", "z"}),
  });

  std::string out;
  serde::writePrestoFrame(first, out);
  serde::writePrestoFrame(second, out);

  auto decoded = serde::decodePrestoFrames(out, pool());
  ASSERT_EQ(2, decoded.size());
  assertEqualVectors(first, decoded[0]);
  assertEqualVectors(second, decoded[1]);
}

TEST_F(PrestoFrameTest, decodeEmptyInput) {
  auto decoded = serde::decodePrestoFrames("", pool());
  ASSERT_TRUE(decoded.empty());
}

// Canonical (sorted-key) type headers make frames byte-deterministic: the
// same type must emit identical bytes across writePrestoFrame calls and
// across type instances (a decode/encode cycle parses a fresh instance).
TEST_F(PrestoFrameTest, framesAreByteDeterministic) {
  auto vector = makeShuffleRow(32);

  std::string first;
  serde::writePrestoFrame(vector, first);
  std::string second;
  serde::writePrestoFrame(vector, second);
  ASSERT_EQ(first, second);

  auto decoded = serde::decodePrestoFrames(first, pool());
  ASSERT_EQ(1, decoded.size());
  std::string third;
  serde::writePrestoFrame(decoded[0], third);
  ASSERT_EQ(first, third);
}

// A row type does not imply a RowVector: a constant or a dictionary over a
// row (a ROW literal from wrapInConstant, a dictionary-encoded row) is not
// one, and the former type-based dispatch threw on it. Such vectors take the
// wrapper path and the flag, not the type, tells the read side to unwrap.
TEST_F(PrestoFrameTest, roundTripWrappedRowVector) {
  auto row = makeShuffleRow(8);
  testRoundTrip(BaseVector::wrapInConstant(4, 1, row));
  testRoundTrip(BaseVector::wrapInDictionary(
      nullptr, makeIndices(16, [](auto i) { return i % 8; }), 16, row));

  auto decoded = roundTripOnce(BaseVector::wrapInDictionary(
      nullptr, makeIndices(16, [](auto i) { return i % 8; }), 16, row));
  ASSERT_NE(nullptr, decoded);
  ASSERT_TRUE(decoded->type()->isRow());
  ASSERT_EQ(16, decoded->size());
}

// A presto page carries the columns only; the row's own null mask travels
// after the payload so top-level null rows survive the round trip.
TEST_F(PrestoFrameTest, roundTripTopLevelNullRows) {
  auto row = makeRowVector(
      std::vector<VectorPtr>{makeNullableFlatVector<int64_t>(
          {1, std::nullopt, 3, std::nullopt, 5})},
      [](auto i) { return i % 2 == 1; });
  ASSERT_NE(nullptr, row->nulls());
  auto decoded = roundTripOnce(row);
  ASSERT_NE(nullptr, decoded);
  ASSERT_NE(nullptr, decoded->as<RowVector>()->nulls());
  assertEqualVectors(row, decoded);

  // The same row without top-level nulls writes no mask and reads back
  // without one.
  auto plain = makeRowVector(std::vector<VectorPtr>{
      makeNullableFlatVector<int64_t>({1, std::nullopt, 3})});
  decoded = roundTripOnce(plain);
  ASSERT_NE(nullptr, decoded);
  ASSERT_EQ(nullptr, decoded->as<RowVector>()->nulls());
}

// Every length is checked against the bytes left and the frame against its
// magic: corrupt or truncated input throws instead of walking the pointer
// out of bounds, and bytes in another format are refused up front.
TEST_F(PrestoFrameTest, rejectsCorruptFrames) {
  auto row = makeShuffleRow(4);
  std::string out;
  serde::writePrestoFrame(row, out);

  // Not a frame: a VectorSaver payload, or any other bytes.
  VELOX_ASSERT_THROW(
      serde::decodePrestoFrames("AAAAAKIAAAB7ImNUeXBlcyI6W", pool()),
      "bad magic");
  // Truncated in the middle of the header, of the type JSON (the length
  // overruns the input), of the payload (same).
  VELOX_ASSERT_THROW(
      serde::decodePrestoFrames(out.substr(0, 3), pool()), "Truncated");
  VELOX_ASSERT_THROW(
      serde::decodePrestoFrames(out.substr(0, 12), pool()),
      "bad type JSON length");
  VELOX_ASSERT_THROW(
      serde::decodePrestoFrames(out.substr(0, out.size() - 3), pool()),
      "bad payload length");
  // Negative lengths: the checks must reject them, not add them to 'pos'.
  auto corrupt = out;
  corrupt[5] = corrupt[6] = corrupt[7] = corrupt[8] = -1; // typeJsonLen
  VELOX_ASSERT_THROW(
      serde::decodePrestoFrames(corrupt, pool()), "bad type JSON length");
  int32_t typeJsonLen = 0;
  std::memcpy(&typeJsonLen, out.data() + 5, sizeof(int32_t));
  const size_t payloadLenPos = 5 + sizeof(int32_t) + typeJsonLen;
  corrupt = out;
  corrupt[payloadLenPos] = corrupt[payloadLenPos + 1] =
      corrupt[payloadLenPos + 2] = corrupt[payloadLenPos + 3] = -1;
  VELOX_ASSERT_THROW(
      serde::decodePrestoFrames(corrupt, pool()), "bad payload length");
}

// Column types the shuffle edges of the Flink path carry beyond the flat
// and dictionary shapes above: nested rows, arrays, maps, decimals, hugeint,
// varbinary and unknown, as top-level vectors and as row children.
TEST_F(PrestoFrameTest, roundTripNestedAndWideTypes) {
  auto decimal = makeNullableFlatVector<int64_t>(
      {1234567, std::nullopt, -7, std::nullopt}, DECIMAL(10, 2));
  auto hugeint = makeNullableFlatVector<int128_t>(
      {int128_t(1) << 100, std::nullopt, -(int128_t(1) << 99)}, HUGEINT());
  auto varbinary = makeNullableFlatVector<std::string>(
      {"\x00\x01", std::nullopt, "abc"}, VARBINARY());
  auto array =
      makeNullableArrayVector<int32_t>({{1, 2}, {}, {3, std::nullopt, 5}});
  auto map = makeMapVector<int32_t, std::string>(
      {{{1, "a"}, {2, std::nullopt}}, {{3, "c"}}, {}});
  auto nested = makeRowVector(std::vector<VectorPtr>{
      makeNullableFlatVector<int32_t>({1, std::nullopt, 3}),
      makeArrayVector<int64_t>({{1, 2, 3}, {4}, {}}),
  });
  auto unknown = BaseVector::create(UNKNOWN(), 3, pool());

  const std::vector<VectorPtr> vectors{
      decimal, hugeint, varbinary, array, map, nested};
  for (const auto& vector : vectors) {
    testRoundTrip(vector);
  }
  testRoundTrip(makeRowVector(
      std::vector<VectorPtr>{decimal, hugeint, varbinary, array, map, nested}));
}

// The presto columnar format has no encoding for UNKNOWN-typed columns, the
// same as velox's own shuffle serializer; the frame refuses them with a
// message instead of reading uninitialized storage.
TEST_F(PrestoFrameTest, rejectsUnknownColumns) {
  auto unknown = BaseVector::create(UNKNOWN(), 3, pool());
  VELOX_ASSERT_THROW(roundTripOnce(unknown), "UNKNOWN-typed columns");
  VELOX_ASSERT_THROW(
      roundTripOnce(makeRowVector(
          std::vector<VectorPtr>{makeFlatVector<int32_t>({1, 2, 3}), unknown})),
      "UNKNOWN-typed columns");
}

// A sliced vector serializes its rows, not its parent's, and an empty row
// vector is a frame like any other.
TEST_F(PrestoFrameTest, roundTripSlicedAndEmptyRows) {
  auto parent = makeShuffleRow(16);
  testRoundTrip(parent->slice(3, 5));
  auto empty = makeRowVector(std::vector<VectorPtr>{
      makeFlatVector<int32_t>({}), makeFlatVector<std::string>({})});
  ASSERT_EQ(0, empty->size());
  auto decoded = roundTripOnce(empty);
  ASSERT_NE(nullptr, decoded);
  ASSERT_EQ(0, decoded->size());
  assertEqualVectors(empty, decoded);
}

} // namespace velox4j
