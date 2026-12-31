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
package io.github.zhztheplayer.velox4j.plan;

import java.util.List;
import java.util.Objects;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonGetter;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.google.common.base.Preconditions;

import io.github.zhztheplayer.velox4j.stateful.StateKeySpec;
import io.github.zhztheplayer.velox4j.type.RowType;
import io.github.zhztheplayer.velox4j.type.Type;

public class GroupAggregationNode extends PlanNode {
  private final PlanNode aggregation;
  private final StateKeySpec stateKeySpec;
  private final RowType outputType;

  @JsonCreator
  public GroupAggregationNode(
      @JsonProperty("id") String id,
      @JsonProperty("aggregation") PlanNode aggregation,
      @JsonProperty("stateKeySpec") StateKeySpec stateKeySpec,
      @JsonProperty("outputType") RowType outputType) {
    super(Preconditions.checkNotNull(id, "id is required"));
    Preconditions.checkArgument(
        aggregation instanceof GroupAggsHandlerNode, "aggregation must be a GroupAggsHandlerNode");
    this.aggregation = aggregation;
    this.outputType = Preconditions.checkNotNull(outputType, "outputType is required");
    this.stateKeySpec = Preconditions.checkNotNull(stateKeySpec, "stateKeySpec is required");

    final List<Integer> channels =
        Preconditions.checkNotNull(
            stateKeySpec.getKeyChannels(), "stateKeySpec.keyChannels is required");
    final List<Type> types =
        Preconditions.checkNotNull(stateKeySpec.getKeyTypes(), "stateKeySpec.keyTypes is required");
    Preconditions.checkArgument(
        channels.size() == types.size(),
        "Expected one type per key channel, got %s channels and %s types",
        channels.size(),
        types.size());
    Preconditions.checkArgument(
        channels.stream().allMatch(Objects::nonNull) && types.stream().allMatch(Objects::nonNull),
        "stateKeySpec key channels and types must not contain null entries");

    final GroupAggsHandlerNode handler = (GroupAggsHandlerNode) aggregation;
    final int expectedColumns = channels.size() + handler.getAggregates().size();
    Preconditions.checkArgument(
        handler.getOutputType().size() == expectedColumns && outputType.size() == expectedColumns,
        "Expected %s output columns (keys plus aggregates), got %s in handler and %s in group",
        expectedColumns,
        handler.getOutputType().size(),
        outputType.size());
  }

  @JsonGetter("stateKeySpec")
  public StateKeySpec getStateKeySpec() {
    return stateKeySpec;
  }

  @JsonGetter("aggregation")
  public PlanNode getAggregation() {
    return aggregation;
  }

  @JsonGetter("outputType")
  public RowType getOutputType() {
    return outputType;
  }

  @Override
  protected List<PlanNode> getSources() {
    return List.of();
  }
}
