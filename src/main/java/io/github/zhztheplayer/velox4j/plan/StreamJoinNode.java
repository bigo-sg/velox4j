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

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonGetter;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.google.common.base.Preconditions;

import io.github.zhztheplayer.velox4j.stateful.StateKeySpec;
import io.github.zhztheplayer.velox4j.type.RowType;

public class StreamJoinNode extends PlanNode {
  private final List<PlanNode> sources;
  private final NestedLoopJoinNode probe;
  private final RowType outputType;
  private final StateKeySpec leftKeyedStateSpec;
  private final StateKeySpec rightKeyedStateSpec;
  private final List<Boolean> filterNullKeys;

  public StreamJoinNode(
      String id,
      PlanNode leftInput,
      PlanNode rightInput,
      NestedLoopJoinNode probe,
      RowType outputType,
      StateKeySpec leftKeyedStateSpec,
      StateKeySpec rightKeyedStateSpec,
      List<Boolean> filterNullKeys) {
    super(id);
    this.sources = List.of(leftInput, rightInput);
    this.probe = probe;
    this.outputType = outputType;
    this.leftKeyedStateSpec = leftKeyedStateSpec;
    this.rightKeyedStateSpec = rightKeyedStateSpec;
    this.filterNullKeys = filterNullKeys;
  }

  @JsonCreator
  private static StreamJoinNode create(
      @JsonProperty("id") String id,
      @JsonProperty("sources") List<PlanNode> sources,
      @JsonProperty("probe") NestedLoopJoinNode probe,
      @JsonProperty("outputType") RowType outputType,
      @JsonProperty("leftKeyedStateSpec") StateKeySpec leftKeyedStateSpec,
      @JsonProperty("rightKeyedStateSpec") StateKeySpec rightKeyedStateSpec,
      @JsonProperty("filterNullKeys") List<Boolean> filterNullKeys) {
    Preconditions.checkArgument(
        sources.size() == 2, "StreamJoinNode should have 2 sources, but has %s", sources.size());
    return new StreamJoinNode(
        id,
        sources.get(0),
        sources.get(1),
        probe,
        outputType,
        leftKeyedStateSpec,
        rightKeyedStateSpec,
        filterNullKeys);
  }

  @Override
  protected List<PlanNode> getSources() {
    return sources;
  }

  @JsonGetter("probe")
  public NestedLoopJoinNode getProbe() {
    return probe;
  }

  @JsonGetter("outputType")
  public RowType getOutputType() {
    return outputType;
  }

  @JsonGetter("leftKeyedStateSpec")
  public StateKeySpec getLeftKeyedStateSpec() {
    return leftKeyedStateSpec;
  }

  @JsonGetter("rightKeyedStateSpec")
  public StateKeySpec getRightKeyedStateSpec() {
    return rightKeyedStateSpec;
  }

  @JsonGetter("filterNullKeys")
  public List<Boolean> getFilterNullKeys() {
    return filterNullKeys;
  }
}
