/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *    http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

#include "Arrow.h"
#include <velox/vector/arrow/Bridge.h>

namespace velox4j {
using namespace facebook::velox;

namespace {

void slice(VectorPtr& in) {
  auto* rowBase = in->as<RowVector>();
  if (!rowBase) {
    return;
  }
  for (auto& child : rowBase->children()) {
    if (child->size() > rowBase->size()) {
      child = child->slice(0, rowBase->size());
    }
  }
}

void flatten(VectorPtr& in) {
  facebook::velox::BaseVector::flattenVector(in);
}

// Nanoseconds hold every Flink precision but only span 1677-2262, microseconds
// span 292,470 years around 1970 and milliseconds Flink's whole timestamp
// range. A vector is exported in the finest unit all its timestamps fit in,
// so the fraction is dropped only where no int64 unit can carry it.
// Timestamps nested in arrays or maps are not inspected and stay
// microseconds.
enum class TimestampUnitChoice : uint8_t { kNano, kMicro, kMilli, kNone };

TimestampUnitChoice unitOf(const Timestamp& timestamp) {
  const int64_t seconds = timestamp.getSeconds();
  const uint64_t nanos = timestamp.getNanos();
  // Timestamp::toNanos() multiplies the seconds in an int64 first, so the
  // last nanosecond below INT64_MIN is left to the microsecond unit.
  constexpr int64_t kMaxNanosecondSeconds = 9'223'372'036;
  if (seconds >= -kMaxNanosecondSeconds && seconds <= kMaxNanosecondSeconds &&
      (seconds < kMaxNanosecondSeconds || nanos <= 854'775'807)) {
    return TimestampUnitChoice::kNano;
  }
  const __int128 micros =
      static_cast<__int128>(seconds) * 1'000'000 + nanos / 1'000;
  if (micros >= INT64_MIN && micros <= INT64_MAX) {
    return TimestampUnitChoice::kMicro;
  }
  const __int128 millis =
      static_cast<__int128>(seconds) * 1'000 + nanos / 1'000'000;
  if (millis >= INT64_MIN && millis <= INT64_MAX) {
    return TimestampUnitChoice::kMilli;
  }
  return TimestampUnitChoice::kNone;
}

TimestampUnitChoice coarser(
    TimestampUnitChoice left,
    TimestampUnitChoice right) {
  return left > right ? left : right;
}

// The finest unit every timestamp of the vector fits in.
TimestampUnitChoice unitOf(const VectorPtr& vector) {
  const auto& type = vector->type();
  if (type->isRow()) {
    auto unit = TimestampUnitChoice::kNano;
    for (const auto& child : vector->as<RowVector>()->children()) {
      unit = coarser(unit, unitOf(child));
    }
    return unit;
  }
  if (type->kind() != TypeKind::TIMESTAMP) {
    return type->isArray() || type->isMap() ? TimestampUnitChoice::kMicro
                                            : TimestampUnitChoice::kNano;
  }
  auto simple = vector->as<SimpleVector<Timestamp>>();
  auto unit = TimestampUnitChoice::kNano;
  for (auto i = 0; i < vector->size(); ++i) {
    if (!vector->isNullAt(i)) {
      unit = coarser(unit, unitOf(simple->valueAt(i)));
    }
  }
  return unit;
}

ArrowOptions makeOptions(const VectorPtr& vector) {
  ArrowOptions options;
  switch (unitOf(vector)) {
    case TimestampUnitChoice::kNano:
      options.timestampUnit = TimestampUnit::kNano;
      break;
    case TimestampUnitChoice::kMicro:
      options.timestampUnit = TimestampUnit::kMicro;
      break;
    case TimestampUnitChoice::kMilli:
      options.timestampUnit = TimestampUnit::kMilli;
      break;
    case TimestampUnitChoice::kNone:
      VELOX_USER_FAIL(
          "A timestamp in the result is outside the range Arrow can carry");
  }
  return options;
}
} // namespace

void fromBaseVectorToArrow(
    VectorPtr vector,
    ArrowSchema* cSchema,
    ArrowArray* cArray) {
  flatten(vector);
  slice(vector);
  auto options = makeOptions(vector);
  exportToArrow(vector, *cSchema, options);
  exportToArrow(vector, *cArray, vector->pool(), options);
}

VectorPtr fromArrowToBaseVector(
    memory::MemoryPool* pool,
    ArrowSchema* cSchema,
    ArrowArray* cArray) {
  return importFromArrowAsOwner(*cSchema, *cArray, pool);
}
} // namespace velox4j
