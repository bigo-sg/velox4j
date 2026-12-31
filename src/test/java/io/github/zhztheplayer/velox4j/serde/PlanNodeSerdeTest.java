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
package io.github.zhztheplayer.velox4j.serde;

import java.util.List;

import org.junit.*;
import org.junit.runner.RunWith;

import io.github.zhztheplayer.velox4j.Velox4j;
import io.github.zhztheplayer.velox4j.aggregate.Aggregate;
import io.github.zhztheplayer.velox4j.aggregate.AggregateStep;
import io.github.zhztheplayer.velox4j.connector.CommitStrategy;
import io.github.zhztheplayer.velox4j.data.BaseVectorTests;
import io.github.zhztheplayer.velox4j.exception.VeloxException;
import io.github.zhztheplayer.velox4j.expression.CallTypedExpr;
import io.github.zhztheplayer.velox4j.expression.ConstantTypedExpr;
import io.github.zhztheplayer.velox4j.expression.FieldAccessTypedExpr;
import io.github.zhztheplayer.velox4j.join.JoinType;
import io.github.zhztheplayer.velox4j.memory.AllocationListener;
import io.github.zhztheplayer.velox4j.memory.MemoryManager;
import io.github.zhztheplayer.velox4j.plan.AggregationNode;
import io.github.zhztheplayer.velox4j.plan.FilterNode;
import io.github.zhztheplayer.velox4j.plan.GroupWindowAggregationNode;
import io.github.zhztheplayer.velox4j.plan.GroupWindowAggsHandlerNode;
import io.github.zhztheplayer.velox4j.plan.HashJoinNode;
import io.github.zhztheplayer.velox4j.plan.KeyGroupPartitionFunctionSpec;
import io.github.zhztheplayer.velox4j.plan.LimitNode;
import io.github.zhztheplayer.velox4j.plan.OrderByNode;
import io.github.zhztheplayer.velox4j.plan.PlanNode;
import io.github.zhztheplayer.velox4j.plan.ProjectNode;
import io.github.zhztheplayer.velox4j.plan.StreamRecordTimestampInserterNode;
import io.github.zhztheplayer.velox4j.plan.TableScanWithWatermarkNode;
import io.github.zhztheplayer.velox4j.plan.TableWriteNode;
import io.github.zhztheplayer.velox4j.plan.ValuesNode;
import io.github.zhztheplayer.velox4j.plan.WatermarkPushDownSpec;
import io.github.zhztheplayer.velox4j.session.Session;
import io.github.zhztheplayer.velox4j.sort.SortOrder;
import io.github.zhztheplayer.velox4j.stateful.StateKeySpec;
import io.github.zhztheplayer.velox4j.test.AutoCloseNativeResources;
import io.github.zhztheplayer.velox4j.test.Velox4jTests;
import io.github.zhztheplayer.velox4j.type.BigIntType;
import io.github.zhztheplayer.velox4j.type.IntegerType;
import io.github.zhztheplayer.velox4j.type.RowType;
import io.github.zhztheplayer.velox4j.variant.BooleanValue;

@RunWith(AutoCloseNativeResources.class)
public class PlanNodeSerdeTest {
  private static MemoryManager memoryManager;
  private static Session session;

  @BeforeClass
  public static void beforeClass() throws Exception {
    Velox4jTests.ensureInitialized();
    memoryManager = MemoryManager.create(AllocationListener.NOOP);
  }

  @AfterClass
  public static void afterClass() throws Exception {
    memoryManager.close();
  }

  @Before
  public void setUp() throws Exception {
    session = Velox4j.newSession(memoryManager);
  }

  @After
  public void tearDown() throws Exception {
    session.close();
  }

  @Test
  public void testSortOrder() {
    final SortOrder order = new SortOrder(true, true);
    SerdeTests.testJavaBeanRoundTrip(order);
  }

  @Test
  public void testAggregateStep() {
    SerdeTests.testJavaBeanRoundTrip(AggregateStep.INTERMEDIATE);
  }

  @Test
  public void testAggregate() {
    final Aggregate aggregate = SerdeTests.newSampleAggregate();
    SerdeTests.testJavaBeanRoundTrip(aggregate);
  }

  @Test
  public void testJoinType() {
    SerdeTests.testJavaBeanRoundTrip(JoinType.LEFT_SEMI_FILTER);
  }

  // Ignored by https://github.com/velox4j/velox4j/issues/104.
  @Ignore
  public void testValuesNode() {
    // The case fails in debug build. Should investigate.
    final PlanNode values =
        ValuesNode.create("id-1", List.of(BaseVectorTests.newSampleRowVector(session)), true, 1);
    SerdeTests.testISerializableRoundTrip(values);
  }

  @Test
  public void testTableScanNode() {
    final PlanNode scan =
        SerdeTests.newSampleTableScanNode("id-1", SerdeTests.newSampleOutputType());
    SerdeTests.testISerializableRoundTrip(scan);
  }

  @Test
  public void testAggregationNode() {
    final AggregationNode aggregationNode = SerdeTests.newSampleAggregationNode("id-2", "id-1");
    SerdeTests.testISerializableRoundTrip(aggregationNode);
  }

  @Test
  public void testGroupWindowAggsHandlerNode() {
    // COUNT(*) with no argument plus SUM(v): the insert-only window supply.
    // The row types carry BIGINT window columns instead of TIMESTAMP: the
    // C++ side of the ISerializable round trip does not preserve the
    // TIMESTAMP precision field (a pre-existing velox4j serde trait, the
    // window property columns of the production shape carry no precision).
    final Aggregate countStar =
        new Aggregate(
            new CallTypedExpr(new BigIntType(), List.of(), "count"),
            List.of(),
            null,
            List.of(),
            List.of(),
            false);
    final Aggregate sum =
        new Aggregate(
            new CallTypedExpr(
                new IntegerType(),
                List.of(FieldAccessTypedExpr.create(new IntegerType(), "v")),
                "sum"),
            List.of(new IntegerType()),
            null,
            List.of(),
            List.of(),
            false);
    final RowType outputType =
        new RowType(
            List.of("k", "cnt", "s", "wstart", "wend"),
            List.of(
                new IntegerType(),
                new BigIntType(),
                new IntegerType(),
                new BigIntType(),
                new BigIntType()));
    final GroupWindowAggsHandlerNode handler =
        new GroupWindowAggsHandlerNode("id-2", outputType, List.of(countStar, sum), 0);
    SerdeTests.testISerializableRoundTrip(handler);
  }

  @Test
  public void testGroupWindowAggregationNode() {
    // The StateKeySpec rides the node's serde (the node stamps the
    // registry name around the bare spec serialization - the C++
    // StateKeySpec::serialize writes no name of its own), so this also
    // covers the spec's field wiring.
    final Aggregate countStar =
        new Aggregate(
            new CallTypedExpr(new BigIntType(), List.of(), "count"),
            List.of(),
            null,
            List.of(),
            List.of(),
            false);
    final RowType inputType =
        new RowType(List.of("k", "ts"), List.of(new IntegerType(), new BigIntType()));
    final RowType outputType =
        new RowType(
            List.of("k", "cnt", "wstart", "wend"),
            List.of(new IntegerType(), new BigIntType(), new BigIntType(), new BigIntType()));
    final GroupWindowAggsHandlerNode handler =
        new GroupWindowAggsHandlerNode("id-2", outputType, List.of(countStar), 0);
    final GroupWindowAggregationNode windowAgg =
        new GroupWindowAggregationNode(
            "id-3",
            handler,
            new StateKeySpec(List.of(0), List.of(new IntegerType())),
            inputType,
            0L,
            false,
            1,
            true,
            2,
            10L,
            2,
            3,
            outputType);
    SerdeTests.testISerializableRoundTrip(windowAgg);
  }

  @Test
  public void testProjectNode() {
    final PlanNode scan =
        SerdeTests.newSampleTableScanNode("id-1", SerdeTests.newSampleOutputType());
    final ProjectNode projectNode =
        new ProjectNode(
            "id-2",
            List.of(scan),
            List.of("foo"),
            List.of(FieldAccessTypedExpr.create(new IntegerType(), "foo")));
    SerdeTests.testISerializableRoundTrip(projectNode);
  }

  @Test
  public void testStreamRecordTimestampInserterNode() {
    final RowType outputType = SerdeTests.newSampleOutputType();
    final PlanNode scan = SerdeTests.newSampleTableScanNode("id-1", outputType);
    final ProjectNode project =
        new ProjectNode(
            "id-2",
            List.of(scan),
            List.of("foo"),
            List.of(FieldAccessTypedExpr.create(new IntegerType(), "foo")));
    final StreamRecordTimestampInserterNode inserter =
        new StreamRecordTimestampInserterNode("id-3", null, project, 0);
    SerdeTests.testISerializableRoundTrip(inserter);
  }

  @Test
  public void testWatermarkPushDownSpec() {
    final WatermarkPushDownSpec spec = newSampleWatermarkPushDownSpec();
    SerdeTests.testISerializableRoundTrip(spec);
  }

  @Test
  public void testKeyGroupPartitionFunctionSpec() {
    final KeyGroupPartitionFunctionSpec spec =
        new KeyGroupPartitionFunctionSpec(SerdeTests.newSampleOutputType(), List.of(0), 128);
    SerdeTests.testISerializableRoundTrip(spec);
  }

  @Test
  public void testKeyGroupPartitionFunctionSpecRejectsInvalidMaxParallelism() {
    for (Integer maxParallelism : new Integer[] {null, 0, -1}) {
      Assert.assertThrows(
          IllegalArgumentException.class,
          () ->
              new KeyGroupPartitionFunctionSpec(
                  SerdeTests.newSampleOutputType(), List.of(0), maxParallelism));
    }
  }

  @Test
  public void testTableScanWithWatermarkNode() {
    final RowType outputType = SerdeTests.newSampleOutputType();
    final TableScanWithWatermarkNode scan =
        new TableScanWithWatermarkNode(
            "id-1",
            outputType,
            SerdeTests.newSampleHiveTableHandle(outputType),
            List.of(),
            newSampleWatermarkPushDownSpec());

    SerdeTests.testISerializableRoundTrip(scan);
    Assert.assertThrows(VeloxException.class, () -> scan.setSources(List.of()));
  }

  private static WatermarkPushDownSpec newSampleWatermarkPushDownSpec() {
    final PlanNode source =
        SerdeTests.newSampleTableScanNode("id-watermark-source", SerdeTests.newSampleOutputType());
    final ProjectNode projectNode =
        new ProjectNode(
            "id-watermark-project",
            List.of(source),
            List.of("rowtime"),
            List.of(FieldAccessTypedExpr.create(new IntegerType(), "foo")));
    return new WatermarkPushDownSpec(projectNode, 1_000L, 200L, 0);
  }

  @Test
  public void testFilterNode() {
    final PlanNode scan =
        SerdeTests.newSampleTableScanNode("id-1", SerdeTests.newSampleOutputType());
    final FilterNode filterNode =
        new FilterNode("id-2", List.of(scan), ConstantTypedExpr.create(new BooleanValue(true)));
    SerdeTests.testISerializableRoundTrip(filterNode);
  }

  @Test
  public void testHashJoinNode() {
    final PlanNode scan1 =
        SerdeTests.newSampleTableScanNode(
            "id-1",
            new RowType(List.of("foo1", "bar1"), List.of(new IntegerType(), new IntegerType())));
    final PlanNode scan2 =
        SerdeTests.newSampleTableScanNode(
            "id-2",
            new RowType(List.of("foo2", "bar2"), List.of(new IntegerType(), new IntegerType())));
    final PlanNode joinNode =
        new HashJoinNode(
            "id-3",
            JoinType.INNER,
            List.of(FieldAccessTypedExpr.create(new IntegerType(), "foo1")),
            List.of(FieldAccessTypedExpr.create(new IntegerType(), "foo2")),
            ConstantTypedExpr.create(new BooleanValue(true)),
            scan1,
            scan2,
            new RowType(
                List.of("foo1", "bar1", "foo2", "bar2"),
                List.of(
                    new IntegerType(), new IntegerType(), new IntegerType(), new IntegerType())),
            false);
    SerdeTests.testISerializableRoundTrip(joinNode);
  }

  @Test
  public void testOrderByNode() {
    final PlanNode scan =
        SerdeTests.newSampleTableScanNode("id-1", SerdeTests.newSampleOutputType());
    final OrderByNode orderByNode =
        new OrderByNode(
            "id-2",
            List.of(scan),
            List.of(FieldAccessTypedExpr.create(new IntegerType(), "foo1")),
            List.of(new SortOrder(true, false)),
            false);
    SerdeTests.testISerializableRoundTrip(orderByNode);
  }

  @Test
  public void testLimitNode() {
    final PlanNode scan =
        SerdeTests.newSampleTableScanNode("id-1", SerdeTests.newSampleOutputType());
    final LimitNode limitNode = new LimitNode("id-2", List.of(scan), 5, 3, false);
    SerdeTests.testISerializableRoundTrip(limitNode);
  }

  @Test
  public void testTableWriteNode() {
    final RowType rowType = SerdeTests.newSampleOutputType();
    final PlanNode scan = SerdeTests.newSampleTableScanNode("id-1", rowType);
    final TableWriteNode tableWriteNode =
        new TableWriteNode(
            "id-2",
            rowType,
            rowType.getNames(),
            SerdeTests.newSampleAggregationNode("id-4", "id-3"),
            "connector-1",
            SerdeTests.newSampleHiveInsertTableHandle(),
            true,
            rowType,
            CommitStrategy.TASK_COMMIT,
            List.of(scan));
    SerdeTests.testISerializableRoundTrip(tableWriteNode);
  }
}
