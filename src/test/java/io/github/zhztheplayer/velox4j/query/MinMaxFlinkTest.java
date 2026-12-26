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
package io.github.zhztheplayer.velox4j.query;

import java.util.List;

import org.apache.arrow.memory.BufferAllocator;
import org.apache.arrow.memory.RootAllocator;
import org.apache.arrow.vector.BigIntVector;
import org.apache.arrow.vector.FieldVector;
import org.apache.arrow.vector.table.Table;
import org.junit.After;
import org.junit.AfterClass;
import org.junit.Assert;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;

import io.github.zhztheplayer.velox4j.Velox4j;
import io.github.zhztheplayer.velox4j.aggregate.Aggregate;
import io.github.zhztheplayer.velox4j.aggregate.AggregateStep;
import io.github.zhztheplayer.velox4j.arrow.Arrow;
import io.github.zhztheplayer.velox4j.config.Config;
import io.github.zhztheplayer.velox4j.config.ConnectorConfig;
import io.github.zhztheplayer.velox4j.data.RowVector;
import io.github.zhztheplayer.velox4j.expression.CallTypedExpr;
import io.github.zhztheplayer.velox4j.expression.FieldAccessTypedExpr;
import io.github.zhztheplayer.velox4j.memory.AllocationListener;
import io.github.zhztheplayer.velox4j.memory.MemoryManager;
import io.github.zhztheplayer.velox4j.plan.AggregationNode;
import io.github.zhztheplayer.velox4j.plan.PlanNode;
import io.github.zhztheplayer.velox4j.plan.ValuesNode;
import io.github.zhztheplayer.velox4j.session.Session;
import io.github.zhztheplayer.velox4j.test.UpIteratorTests;
import io.github.zhztheplayer.velox4j.test.Velox4jTests;
import io.github.zhztheplayer.velox4j.type.BigIntType;
import io.github.zhztheplayer.velox4j.type.RowType;

/** MIN/MAX under the FLINK preset on the ordinary, non-streaming aggregation path. */
public class MinMaxFlinkTest {
  private static MemoryManager memoryManager;
  private Session session;
  private BufferAllocator allocator;

  @BeforeClass
  public static void beforeClass() throws Exception {
    Velox4jTests.ensureInitializedForFlink();
    memoryManager = MemoryManager.create(AllocationListener.NOOP);
  }

  @AfterClass
  public static void afterClass() throws Exception {
    memoryManager.close();
  }

  @Before
  public void setUp() throws Exception {
    session = Velox4j.newSession(memoryManager);
    allocator = new RootAllocator();
  }

  @After
  public void tearDown() throws Exception {
    if (allocator != null) {
      allocator.close();
      allocator = null;
    }
    if (session != null) {
      session.close();
      session = null;
    }
  }

  @Test
  public void testMinMaxBigintRegisteredUnderFlinkPreset() {
    final RowVector input = makeInput();
    final PlanNode values = ValuesNode.create("id-1", List.of(input), true, 1);
    input.close();

    final AggregationNode aggregation =
        new AggregationNode(
            "id-2",
            AggregateStep.SINGLE,
            List.of(),
            List.of(),
            List.of("min", "max", "min_with_retract", "max_with_retract"),
            List.of(
                newAggregate("min"),
                newAggregate("max"),
                newAggregate("min_with_retract"),
                newAggregate("max_with_retract")),
            false,
            List.of(values),
            null,
            List.of());
    final Query query = new Query(aggregation, Config.empty(), ConnectorConfig.empty());
    final SerialTask task = session.queryOps().execute(query);
    UpIteratorTests.assertIterator(task)
        .assertNumRowVectors(1)
        .assertRowVector(
            0,
            output -> {
              final RowType outputType = (RowType) output.getType();
              final List<String> names =
                  List.of("min", "max", "min_with_retract", "max_with_retract");
              Assert.assertEquals(names, outputType.getNames());
              for (int i = 0; i < names.size(); i++) {
                Assert.assertTrue(outputType.getChildren().get(i) instanceof BigIntType);
              }
              final long[] expected = {2L, 9L, 2L, 9L};
              try (final Table table = Arrow.toArrowTable(allocator, output)) {
                for (int i = 0; i < names.size(); i++) {
                  try (final FieldVector field = table.getVectorCopy(names.get(i))) {
                    final BigIntVector resultValues = (BigIntVector) field;
                    Assert.assertEquals(1, resultValues.getValueCount());
                    Assert.assertFalse(resultValues.isNull(0));
                    Assert.assertEquals(expected[i], resultValues.get(0));
                  }
                }
              }
            })
        .run();
  }

  private Aggregate newAggregate(String name) {
    return new Aggregate(
        new CallTypedExpr(
            new BigIntType(),
            List.of(FieldAccessTypedExpr.create(new BigIntType(), "value")),
            name),
        List.of(new BigIntType()),
        null,
        List.of(),
        List.of(),
        false);
  }

  private RowVector makeInput() {
    final BigIntVector value = new BigIntVector("value", allocator);
    value.allocateNew(4);
    value.setSafe(0, 5L);
    value.setNull(1);
    value.setSafe(2, 2L);
    value.setSafe(3, 9L);
    value.setValueCount(4);
    final RowVector rv;
    try (final Table table = new Table(List.of(value))) {
      rv = session.arrowOps().fromArrowTable(allocator, table);
    }
    return rv;
  }
}
