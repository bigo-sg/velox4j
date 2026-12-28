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

import java.util.HashMap;
import java.util.List;
import java.util.Map;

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

/**
 * COUNT under the FLINK preset on the ordinary aggregation path. The plan exercises both COUNT(*)
 * and COUNT(nullable expression), using only ValuesNode and AggregationNode without streaming
 * group-aggregation or keyed-state dependencies.
 */
public class CountFlinkTest {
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
  public void testCountStarAndNullableExpression() {
    final RowVector input =
        makeInput(new long[] {0, 0, 1, 1, 2}, new Long[] {1L, null, 2L, 3L, null});
    final PlanNode values = ValuesNode.create("id-1", List.of(input), true, 1);
    input.close();
    final AggregationNode aggregation =
        new AggregationNode(
            "id-2",
            AggregateStep.SINGLE,
            List.of(FieldAccessTypedExpr.create(new BigIntType(), "regionkey")),
            List.of(),
            List.of("count_star", "count_nullable"),
            List.of(
                new Aggregate(
                    new CallTypedExpr(new BigIntType(), List.of(), "count"),
                    List.of(),
                    null,
                    List.of(),
                    List.of(),
                    false),
                new Aggregate(
                    new CallTypedExpr(
                        new BigIntType(),
                        List.of(FieldAccessTypedExpr.create(new BigIntType(), "value")),
                        "count"),
                    List.of(new BigIntType()),
                    null,
                    List.of(),
                    List.of(),
                    false)),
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
              Assert.assertEquals(
                  List.of("regionkey", "count_star", "count_nullable"), outputType.getNames());
              Assert.assertEquals(3, outputType.getChildren().size());
              Assert.assertTrue(outputType.getChildren().get(1) instanceof BigIntType);
              Assert.assertTrue(outputType.getChildren().get(2) instanceof BigIntType);

              final Map<Long, long[]> counts = readCountsByKey(output);
              Assert.assertEquals(3, counts.size());
              Assert.assertArrayEquals(new long[] {2, 1}, counts.get(0L));
              Assert.assertArrayEquals(new long[] {2, 2}, counts.get(1L));
              // COUNT(*) includes the row; COUNT(value) ignores its null value.
              Assert.assertArrayEquals(new long[] {1, 0}, counts.get(2L));
            })
        .run();
  }

  private RowVector makeInput(long[] regionkeys, Long[] values) {
    final BigIntVector regionkey = new BigIntVector("regionkey", allocator);
    final BigIntVector value = new BigIntVector("value", allocator);
    regionkey.allocateNew(regionkeys.length);
    value.allocateNew(values.length);
    for (int i = 0; i < regionkeys.length; i++) {
      regionkey.setSafe(i, regionkeys[i]);
      if (values[i] == null) {
        value.setNull(i);
      } else {
        value.setSafe(i, values[i]);
      }
    }
    regionkey.setValueCount(regionkeys.length);
    value.setValueCount(values.length);
    final RowVector rv;
    try (final Table table = new Table(List.of(regionkey, value))) {
      rv = session.arrowOps().fromArrowTable(allocator, table);
    }
    return rv;
  }

  private Map<Long, long[]> readCountsByKey(RowVector output) {
    final Map<Long, long[]> result = new HashMap<>();
    try (final Table table = Arrow.toArrowTable(allocator, output);
        final FieldVector keys = table.getVectorCopy("regionkey");
        final FieldVector countStar = table.getVectorCopy("count_star");
        final FieldVector countNullable = table.getVectorCopy("count_nullable")) {
      final BigIntVector keyVector = (BigIntVector) keys;
      final BigIntVector countStarVector = (BigIntVector) countStar;
      final BigIntVector countNullableVector = (BigIntVector) countNullable;
      Assert.assertEquals(keyVector.getValueCount(), countStarVector.getValueCount());
      Assert.assertEquals(keyVector.getValueCount(), countNullableVector.getValueCount());
      for (int i = 0; i < keyVector.getValueCount(); i++) {
        result.put(
            keyVector.get(i), new long[] {countStarVector.get(i), countNullableVector.get(i)});
      }
    }
    return result;
  }
}
