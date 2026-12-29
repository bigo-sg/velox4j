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
import com.fasterxml.jackson.annotation.JsonProperty;
import com.google.common.base.Preconditions;

import io.github.zhztheplayer.velox4j.expression.FieldAccessTypedExpr;
import io.github.zhztheplayer.velox4j.join.JoinType;
import io.github.zhztheplayer.velox4j.type.RowType;

/**
 * The velox core::IndexLookupJoinNode of a lookup join: every probe row looks its equality keys up
 * in the index source behind the lookup table scan ({@code sources[1]} must be a {@link
 * TableScanNode} whose table handle supports index lookup). The first version serves one equality
 * key, INNER join, no filter and no extra IN/BETWEEN condition; the native index source rejects
 * other shapes.
 */
public final class IndexLookupJoinNode extends AbstractJoinNode {
  @JsonCreator
  public IndexLookupJoinNode(
      @JsonProperty("id") String id,
      @JsonProperty("joinType") JoinType joinType,
      @JsonProperty("leftKeys") List<FieldAccessTypedExpr> leftKeys,
      @JsonProperty("rightKeys") List<FieldAccessTypedExpr> rightKeys,
      @JsonProperty("sources") List<PlanNode> sources,
      @JsonProperty("outputType") RowType outputType) {
    super(id, joinType, leftKeys, rightKeys, null, sources.get(0), sources.get(1), outputType);
    Preconditions.checkArgument(
        sources.size() == 2,
        "IndexLookupJoinNode should have 2 sources, but has %s",
        sources.size());
  }
}
