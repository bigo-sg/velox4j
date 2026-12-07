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
import org.apache.arrow.vector.TinyIntVector;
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
import io.github.zhztheplayer.velox4j.type.TinyIntType;

/**
 * SUM under the FLINK preset on the ordinary aggregation path. Flink SUM preserves TINYINT and
 * wraps at byte width, unlike the baseline's BIGINT result. The plan uses only ValuesNode and
 * AggregationNode, so this check has no streaming group-aggregation or keyed-state dependency.
 */
public class SumFlinkTest {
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
  public void testSumTinyintUsesFlinkTypeAndWraparound() {
    final RowVector input =
        makeInput(new long[] {0, 0, 1, 1, 1, 2, 2}, new Byte[] {127, 1, 10, 20, null, -7, 2});
    final PlanNode values = ValuesNode.create("id-1", List.of(input), true, 1);
    // ValuesNode embeds a serialized copy, so the input is no longer needed.
    input.close();
    final AggregationNode aggregation =
        new AggregationNode(
            "id-2",
            AggregateStep.SINGLE,
            List.of(FieldAccessTypedExpr.create(new BigIntType(), "regionkey")),
            List.of(),
            List.of("sum"),
            List.of(
                new Aggregate(
                    new CallTypedExpr(
                        new TinyIntType(),
                        List.of(FieldAccessTypedExpr.create(new TinyIntType(), "value")),
                        "sum"),
                    List.of(new TinyIntType()),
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
              Assert.assertEquals(List.of("regionkey", "sum"), outputType.getNames());
              Assert.assertEquals(2, outputType.getChildren().size());
              Assert.assertTrue(outputType.getChildren().get(1) instanceof TinyIntType);

              final Map<Long, Byte> sumByKey = readSumByKey(output);
              Assert.assertEquals(3, sumByKey.size());
              // Java byte arithmetic wraps 127 + 1 to -128.
              Assert.assertEquals(Byte.valueOf((byte) -128), sumByKey.get(0L));
              // Nulls are ignored: 10 + 20 = 30.
              Assert.assertEquals(Byte.valueOf((byte) 30), sumByKey.get(1L));
              Assert.assertEquals(Byte.valueOf((byte) -5), sumByKey.get(2L));
            })
        .run();
  }

  private RowVector makeInput(long[] regionkeys, Byte[] values) {
    final BigIntVector regionkey = new BigIntVector("regionkey", allocator);
    final TinyIntVector value = new TinyIntVector("value", allocator);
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

  private Map<Long, Byte> readSumByKey(RowVector output) {
    final Map<Long, Byte> result = new HashMap<>();
    try (final Table table = Arrow.toArrowTable(allocator, output);
        final FieldVector keys = table.getVectorCopy("regionkey");
        final FieldVector sums = table.getVectorCopy("sum")) {
      final BigIntVector keyVector = (BigIntVector) keys;
      final TinyIntVector sumVector = (TinyIntVector) sums;
      Assert.assertEquals(keyVector.getValueCount(), sumVector.getValueCount());
      for (int i = 0; i < keyVector.getValueCount(); i++) {
        result.put(keyVector.get(i), sumVector.get(i));
      }
    }
    return result;
  }
}
