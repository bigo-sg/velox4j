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

import io.github.zhztheplayer.velox4j.aggregate.Aggregate;
import io.github.zhztheplayer.velox4j.type.RowType;

public class GroupAggsHandlerNode extends PlanNode {
  private final RowType inputType;
  private final RowType outputType;
  private final List<Aggregate> aggregates;
  private final boolean generateUpdateBefore;
  private final boolean needRetraction;

  @JsonCreator
  public GroupAggsHandlerNode(
      @JsonProperty("id") String id,
      @JsonProperty("inputType") RowType inputType,
      @JsonProperty("outputType") RowType outputType,
      @JsonProperty("aggregates") List<Aggregate> aggregates,
      @JsonProperty("generateUpdateBefore") boolean generateUpdateBefore,
      @JsonProperty("needRetraction") boolean needRetraction) {
    super(Preconditions.checkNotNull(id, "id is required"));
    this.inputType = Preconditions.checkNotNull(inputType, "inputType is required");
    this.outputType = Preconditions.checkNotNull(outputType, "outputType is required");
    Preconditions.checkNotNull(aggregates, "aggregates is required");
    Preconditions.checkArgument(
        aggregates.stream().allMatch(Objects::nonNull), "aggregates must not contain null entries");
    this.aggregates = List.copyOf(aggregates);
    this.generateUpdateBefore = generateUpdateBefore;
    this.needRetraction = needRetraction;
  }

  @JsonGetter("inputType")
  public RowType getInputType() {
    return inputType;
  }

  @JsonGetter("outputType")
  public RowType getOutputType() {
    return outputType;
  }

  @JsonGetter("aggregates")
  public List<Aggregate> getAggregates() {
    return aggregates;
  }

  @JsonGetter("generateUpdateBefore")
  public boolean generateUpdateBefore() {
    return generateUpdateBefore;
  }

  @JsonGetter("needRetraction")
  public boolean needRetraction() {
    return needRetraction;
  }

  @Override
  protected List<PlanNode> getSources() {
    return List.of();
  }
}
