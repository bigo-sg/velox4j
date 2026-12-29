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

import java.util.Collections;
import java.util.List;

import org.junit.Assert;
import org.junit.Test;

import io.github.zhztheplayer.velox4j.aggregate.Aggregate;
import io.github.zhztheplayer.velox4j.serde.SerdeTests;
import io.github.zhztheplayer.velox4j.stateful.StateKeySpec;
import io.github.zhztheplayer.velox4j.type.IntegerType;
import io.github.zhztheplayer.velox4j.type.RowType;

public class GroupAggregationNodeTest {
  private final RowType input = SerdeTests.newSampleOutputType();
  private final RowType output = SerdeTests.newSampleOutputType();
  private final RowType oneColumn = new RowType(List.of("s"), List.of(new IntegerType()));
  private final List<Aggregate> calls = List.of(SerdeTests.newSampleAggregate());
  private final StateKeySpec key = new StateKeySpec(List.of(0), List.of(new IntegerType()));

  private GroupAggsHandlerNode handler(RowType type) {
    return new GroupAggsHandlerNode("handler", input, type, calls, true, false);
  }

  @Test
  public void rejectsMissingHandlerMetadata() {
    Assert.assertThrows(
        NullPointerException.class,
        () -> new GroupAggsHandlerNode("h", null, output, calls, true, false));
    Assert.assertThrows(NullPointerException.class, () -> handler(null));
    Assert.assertThrows(
        NullPointerException.class,
        () -> new GroupAggsHandlerNode("h", input, output, null, true, false));
    Assert.assertThrows(
        IllegalArgumentException.class,
        () ->
            new GroupAggsHandlerNode(
                "h", input, output, Collections.singletonList(null), true, false));
  }

  @Test
  public void rejectsMissingPlanMetadata() {
    Assert.assertThrows(
        NullPointerException.class,
        () -> new GroupAggregationNode(null, handler(output), key, output));
    Assert.assertThrows(
        NullPointerException.class,
        () -> new GroupAggsHandlerNode(null, input, output, calls, true, false));
    Assert.assertThrows(
        IllegalArgumentException.class, () -> new GroupAggregationNode("g", null, key, output));
    Assert.assertThrows(
        NullPointerException.class,
        () -> new GroupAggregationNode("g", handler(output), key, null));
    final NullPointerException error =
        Assert.assertThrows(
            NullPointerException.class,
            () -> new GroupAggregationNode("g", handler(output), null, output));
    Assert.assertTrue(error.getMessage().contains("stateKeySpec"));
  }

  @Test
  public void rejectsIncompleteKeys() {
    final GroupAggsHandlerNode handler = handler(output);
    for (StateKeySpec invalid :
        List.of(
            new StateKeySpec(null, key.getKeyTypes()),
            new StateKeySpec(key.getKeyChannels(), null))) {
      Assert.assertThrows(
          NullPointerException.class,
          () -> new GroupAggregationNode("g", handler, invalid, output));
    }
    for (StateKeySpec invalid :
        List.of(
            new StateKeySpec(key.getKeyChannels(), List.of()),
            new StateKeySpec(Collections.singletonList(null), key.getKeyTypes()),
            new StateKeySpec(key.getKeyChannels(), Collections.singletonList(null)))) {
      Assert.assertThrows(
          IllegalArgumentException.class,
          () -> new GroupAggregationNode("g", handler, invalid, output));
    }
  }

  @Test
  public void requiresOneOutputColumnPerKeyAndAggregate() {
    Assert.assertThrows(
        IllegalArgumentException.class,
        () -> new GroupAggregationNode("g", handler(oneColumn), key, output));
    Assert.assertThrows(
        IllegalArgumentException.class,
        () -> new GroupAggregationNode("g", handler(output), key, oneColumn));
    Assert.assertThrows(
        IllegalArgumentException.class,
        () -> new GroupAggregationNode("g", handler(oneColumn), key, oneColumn));
  }
}
