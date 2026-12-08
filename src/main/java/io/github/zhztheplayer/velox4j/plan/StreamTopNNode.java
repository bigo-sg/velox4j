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

import io.github.zhztheplayer.velox4j.stateful.KeyedStateSpec;
import io.github.zhztheplayer.velox4j.type.RowType;

public class StreamTopNNode extends PlanNode {
  private final List<PlanNode> sources;
  private final RowType outputType;
  private PlanNode topN;
  PartitionFunctionSpec sortKeySelectorSpec;

  private Boolean generateUpdateBefore;
  private Boolean outputRankNumber;
  private Long cacheSize;
  private final Long rankStart;
  private final KeyedStateSpec keyedStateSpec;
  private final RowType inputType;
  private final Boolean firstN;

  @JsonCreator
  public StreamTopNNode(
      @JsonProperty("id") String id,
      @JsonProperty("sources") List<PlanNode> sources,
      @JsonProperty("topN") PlanNode topN,
      @JsonProperty("sortKeySelectorSpec") PartitionFunctionSpec sortKeySelectorSpec,
      @JsonProperty("outputType") RowType outputType,
      @JsonProperty("generateUpdateBefore") Boolean generateUpdateBefore,
      @JsonProperty("outputRankNumber") Boolean outputRankNumber,
      @JsonProperty("cacheSize") Long cacheSize,
      @JsonProperty("rankStart") Long rankStart,
      @JsonProperty("keyedStateSpec") KeyedStateSpec keyedStateSpec,
      @JsonProperty("inputType") RowType inputType,
      @JsonProperty("firstN") Boolean firstN) {
    super(id);
    this.sources = sources;
    this.topN = topN;
    this.sortKeySelectorSpec = sortKeySelectorSpec;
    this.outputType = outputType;
    this.generateUpdateBefore = generateUpdateBefore;
    this.outputRankNumber = outputRankNumber;
    // The five keys are required: the plan JSON is regenerated per task
    // over JNI and there is no persisted format, so a missing key is a real
    // field mismatch between the writer and this mirror and fails loud
    // instead of deserializing as a default (the C++ side reads them
    // unconditionally and checks the spec and the input type non-null; the
    // firstN flag decides the rank operator class, so a silent false would
    // route a FirstN plan to the Top1 or TopN operator).
    this.cacheSize = Objects.requireNonNull(cacheSize, "StreamTopNNode.cacheSize is required");
    this.rankStart = Objects.requireNonNull(rankStart, "StreamTopNNode.rankStart is required");
    this.keyedStateSpec =
        Objects.requireNonNull(keyedStateSpec, "StreamTopNNode.keyedStateSpec is required");
    this.inputType = Objects.requireNonNull(inputType, "StreamTopNNode.inputType is required");
    this.firstN = Objects.requireNonNull(firstN, "StreamTopNNode.firstN is required");
  }

  @Override
  protected List<PlanNode> getSources() {
    return sources;
  }

  @JsonGetter("outputType")
  public RowType getOutputType() {
    return outputType;
  }

  @JsonGetter("topN")
  public PlanNode getTopN() {
    return topN;
  }

  @JsonGetter("sortKeySelectorSpec")
  public PartitionFunctionSpec getSortKeySelectorSpec() {
    return sortKeySelectorSpec;
  }

  @JsonGetter("generateUpdateBefore")
  public Boolean generateUpdateBefore() {
    return generateUpdateBefore;
  }

  @JsonGetter("outputRankNumber")
  public Boolean outputRankNumber() {
    return outputRankNumber;
  }

  @JsonGetter("cacheSize")
  public Long getCacheSize() {
    return cacheSize;
  }

  @JsonGetter("rankStart")
  public Long getRankStart() {
    return rankStart;
  }

  @JsonGetter("keyedStateSpec")
  public KeyedStateSpec getKeyedStateSpec() {
    return keyedStateSpec;
  }

  @JsonGetter("inputType")
  public RowType getInputType() {
    return inputType;
  }

  /** The FirstN shape flag: the translation identified a single proctime ascending sort key. */
  @JsonGetter("firstN")
  public Boolean firstN() {
    return firstN;
  }
}
