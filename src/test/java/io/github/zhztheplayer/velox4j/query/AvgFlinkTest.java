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
 * avg under the FLINK preset on the ordinary aggregation path. The FLINK preset registers the
 * flinksql aggregate family over the sparksql baseline, so 'avg' resolves with Flink semantics:
 * avg(BIGINT) yields BIGINT with truncating division instead of the sparksql DOUBLE average. The
 * plan is a plain ValuesNode -> AggregationNode, so the check needs neither the streaming
 * group-aggregation nodes nor a keyed-state backend. The task is released with the session in
 * tearDown, the way the other query tests release it.
 */
public class AvgFlinkTest {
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

  // Groups are chosen so Flink's truncating BIGINT average differs from sparksql's DOUBLE
  // average for two of the three keys: key 0 averages 0.5 -> 0, key 1 averages 20.33... -> 20,
  // and key 2 averages exactly 7.
  @Test
  public void testAvgBigintTruncatesUnderFlinkPreset() {
    final RowVector input =
        makeInput(new long[] {0, 0, 1, 1, 1, 2}, new long[] {0, 1, 10, 20, 31, 7});
    final PlanNode values = ValuesNode.create("id-1", List.of(input), true, 1);
    // The values node embeds a serialized copy; the input vector is not needed any more.
    input.close();
    final AggregationNode aggregation =
        new AggregationNode(
            "id-2",
            AggregateStep.SINGLE,
            List.of(FieldAccessTypedExpr.create(new BigIntType(), "regionkey")),
            List.of(),
            List.of("avg"),
            List.of(
                new Aggregate(
                    new CallTypedExpr(
                        new BigIntType(),
                        List.of(FieldAccessTypedExpr.create(new BigIntType(), "nationkey")),
                        "avg"),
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
              // The avg column comes back as BIGINT, the declared Flink result type.
              final RowType outputType = (RowType) output.getType();
              Assert.assertEquals(List.of("regionkey", "avg"), outputType.getNames());
              Assert.assertEquals(2, outputType.getChildren().size());
              Assert.assertTrue(outputType.getChildren().get(1) instanceof BigIntType);

              final Map<Long, Long> avgByKey = readAvgByKey(output);
              Assert.assertEquals(3, avgByKey.size());
              Assert.assertEquals(0L, (long) avgByKey.get(0L));
              Assert.assertEquals(20L, (long) avgByKey.get(1L));
              Assert.assertEquals(7L, (long) avgByKey.get(2L));
            })
        .run();
  }

  private RowVector makeInput(long[] regionkeys, long[] nationkeys) {
    final BigIntVector regionkey = new BigIntVector("regionkey", allocator);
    final BigIntVector nationkey = new BigIntVector("nationkey", allocator);
    regionkey.allocateNew(regionkeys.length);
    nationkey.allocateNew(nationkeys.length);
    for (int i = 0; i < regionkeys.length; i++) {
      regionkey.setSafe(i, regionkeys[i]);
      nationkey.setSafe(i, nationkeys[i]);
    }
    regionkey.setValueCount(regionkeys.length);
    nationkey.setValueCount(nationkeys.length);
    // The Arrow table is only the carrier into velox: it is closed once the import is done,
    // so nothing is left on the Arrow allocator at teardown.
    final RowVector rv;
    try (final Table table = new Table(List.of(regionkey, nationkey))) {
      rv = session.arrowOps().fromArrowTable(allocator, table);
    }
    return rv;
  }

  // key -> avg, read through Arrow. The output order of the aggregation is not part of the
  // contract, so the values are matched by key.
  private Map<Long, Long> readAvgByKey(RowVector output) {
    final Map<Long, Long> result = new HashMap<>();
    try (final Table table = Arrow.toArrowTable(allocator, output);
        final FieldVector keys = table.getVectorCopy("regionkey");
        final FieldVector avgs = table.getVectorCopy("avg")) {
      final BigIntVector keyVector = (BigIntVector) keys;
      final BigIntVector avgVector = (BigIntVector) avgs;
      Assert.assertEquals(keyVector.getValueCount(), avgVector.getValueCount());
      for (int i = 0; i < keyVector.getValueCount(); i++) {
        result.put(keyVector.get(i), avgVector.get(i));
      }
    }
    return result;
  }
}
