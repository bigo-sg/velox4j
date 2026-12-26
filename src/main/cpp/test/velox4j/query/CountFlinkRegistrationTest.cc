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

#include <gtest/gtest.h>

#include <velox/core/QueryConfig.h>
#include <velox/exec/Aggregate.h>
#include <velox/experimental/stateful/agg/RetractableAggregate.h>
#include <velox/type/Type.h>
#include <velox4j/test/Init.h>

namespace velox4j {

using namespace facebook::velox;

class CountFlinkRegistrationTest : public testing::Test {
 protected:
  static void SetUpTestCase() {
    testingEnsureInitializedForFlink();
  }

  void expectRetractable(const std::vector<TypePtr>& inputTypes) {
    auto count = exec::Aggregate::create(
        "count",
        core::AggregationNode::Step::kSingle,
        inputTypes,
        BIGINT(),
        core::QueryConfig({}));
    ASSERT_NE(nullptr, count);
    // The Spark/Presto baseline count does not implement this interface. This
    // distinguishes the Flink registration from a baseline fallback.
    EXPECT_NE(
        dynamic_cast<stateful::RetractableAggregate*>(count.get()), nullptr);
  }
};

TEST_F(
    CountFlinkRegistrationTest,
    countStarAndExpressionUseFlinkImplementation) {
  expectRetractable({});
  expectRetractable({BIGINT()});
}

} // namespace velox4j
