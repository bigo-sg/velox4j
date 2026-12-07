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

import io.github.zhztheplayer.velox4j.expression.ConstantTypedExpr;
import io.github.zhztheplayer.velox4j.type.RowType;

public class HashPartitionFunctionSpec extends PartitionFunctionSpec {
  private final RowType inputType;
  private final List<Integer> keyChannels;
  private final List<ConstantTypedExpr> constants;

  @JsonCreator
  public HashPartitionFunctionSpec(
      @JsonProperty("inputType") RowType inputType,
      @JsonProperty("keyChannels") List<Integer> keyChannels,
      @JsonProperty("constants") List<ConstantTypedExpr> constants) {
    super();
    this.inputType = inputType;
    this.keyChannels = keyChannels;
    // A JSON without "constants" reads as no constants rather than null: the mapper does
    // not fail on a missing creator property, and a null would be dropped again on the next
    // serialization while the C++ spec always reads the field.
    this.constants = constants == null ? List.of() : constants;
  }

  public HashPartitionFunctionSpec(RowType inputType, List<Integer> keyChannels) {
    this(inputType, keyChannels, List.of());
  }

  @JsonGetter("inputType")
  public RowType getInputType() {
    return inputType;
  }

  @JsonGetter("keyChannels")
  public List<Integer> getKeyChannels() {
    return keyChannels;
  }

  @JsonGetter("constants")
  public List<ConstantTypedExpr> getConstants() {
    return constants;
  }
}
