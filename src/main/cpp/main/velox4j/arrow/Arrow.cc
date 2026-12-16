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

// Nanoseconds hold every Flink precision but only span 1677-2262, while
// microseconds span Flink's whole timestamp range. A vector is exported as
// nanoseconds when all its timestamps fit, and as microseconds otherwise
// (timestamps nested in arrays or maps are not inspected and stay
// microseconds).
constexpr int64_t kMaxNanosecondSeconds = 9'223'372'036;

bool fitsNanoseconds(const VectorPtr& vector) {
  const auto& type = vector->type();
  if (type->isRow()) {
    for (const auto& child : vector->as<RowVector>()->children()) {
      if (!fitsNanoseconds(child)) {
        return false;
      }
    }
    return true;
  }
  if (type->kind() != TypeKind::TIMESTAMP) {
    return !(type->isArray() || type->isMap());
  }
  auto simple = vector->as<SimpleVector<Timestamp>>();
  for (auto i = 0; i < vector->size(); ++i) {
    if (!vector->isNullAt(i)) {
      const auto seconds = simple->valueAt(i).getSeconds();
      if (seconds > kMaxNanosecondSeconds || seconds < -kMaxNanosecondSeconds) {
        return false;
      }
    }
  }
  return true;
}

ArrowOptions makeOptions(const VectorPtr& vector) {
  ArrowOptions options;
  options.timestampUnit =
      fitsNanoseconds(vector) ? TimestampUnit::kNano : TimestampUnit::kMicro;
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
