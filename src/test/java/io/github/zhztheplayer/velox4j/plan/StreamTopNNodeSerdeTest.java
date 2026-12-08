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

import com.fasterxml.jackson.databind.JsonNode;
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
import io.github.zhztheplayer.velox4j.arrow.Arrow;
import io.github.zhztheplayer.velox4j.config.Config;
import io.github.zhztheplayer.velox4j.config.ConnectorConfig;
import io.github.zhztheplayer.velox4j.connector.ConnectorSplit;
import io.github.zhztheplayer.velox4j.connector.ExternalStreamConnectorSplit;
import io.github.zhztheplayer.velox4j.connector.ExternalStreamTableHandle;
import io.github.zhztheplayer.velox4j.connector.ExternalStreams;
import io.github.zhztheplayer.velox4j.data.RowVector;
import io.github.zhztheplayer.velox4j.expression.FieldAccessTypedExpr;
import io.github.zhztheplayer.velox4j.iterator.UpIterator;
import io.github.zhztheplayer.velox4j.jni.JniApiTests;
import io.github.zhztheplayer.velox4j.jni.LocalSession;
import io.github.zhztheplayer.velox4j.memory.AllocationListener;
import io.github.zhztheplayer.velox4j.memory.MemoryManager;
import io.github.zhztheplayer.velox4j.query.Query;
import io.github.zhztheplayer.velox4j.query.SerialTask;
import io.github.zhztheplayer.velox4j.serde.Serde;
import io.github.zhztheplayer.velox4j.serde.SerdeTests;
import io.github.zhztheplayer.velox4j.serializable.ISerializable;
import io.github.zhztheplayer.velox4j.serializable.ISerializableCo;
import io.github.zhztheplayer.velox4j.session.Session;
import io.github.zhztheplayer.velox4j.sort.SortOrder;
import io.github.zhztheplayer.velox4j.stateful.KeyedStateBackendParameters;
import io.github.zhztheplayer.velox4j.stateful.KeyedStateSpec;
import io.github.zhztheplayer.velox4j.stateful.StatefulElement;
import io.github.zhztheplayer.velox4j.test.Velox4jTests;
import io.github.zhztheplayer.velox4j.type.BigIntType;
import io.github.zhztheplayer.velox4j.type.RowType;

/**
 * StreamTopNNode serde (Java construct -> plan JSON -> native deserialization) plus the execution
 * chain: a scan/rank StatefulPlanNode tree built in Java as the upstream three-piece shape
 * (StreamRankNode -> StreamTopNNode -> TopN child) runs the native rank operators end to end and
 * the changelog reaches the Java side through the merged $row_kind column. The mirror covers the
 * upstream fields, the four rank fields (rankStart, the nested KeyedStateSpec, inputType and the
 * firstN flag) and the core TopN child as the sort specification and rankEnd carrier; the
 * required-key fail-loud covers cacheSize and the four rank keys. The execution chain runs the
 * grouped TopN forms with and without the row number, the grouped Top1 form with and without the
 * row number (the [1,1] rank range: one stored row per key, +I for the first row, (-U, +U) for a
 * strictly better row) and the grouped FirstN form (the firstN flag: the first N rows of a key in
 * arrival order with their arrival rank, +I only). The KeyGroupPartitionFunctionSpec mirror keeps
 * its upstream serde coverage.
 */
public class StreamTopNNodeSerdeTest {
  private static final String CONNECTOR_ID = "connector-external-stream";
  private static final String ROW_KIND_COLUMN_NAME = "$row_kind";
  private static MemoryManager memoryManager;
  private Session session;
  private RootAllocator allocator;
  private SerialTask task;

  @BeforeClass
  public static void beforeClass() {
    Velox4jTests.ensureInitialized();
    memoryManager = MemoryManager.create(AllocationListener.NOOP);
  }

  @AfterClass
  public static void afterClass() {
    memoryManager.close();
  }

  @Before
  public void setUp() {
    session = Velox4j.newSession(memoryManager);
    allocator = new RootAllocator();
  }

  @After
  public void tearDown() {
    if (task != null) {
      task.close();
      task = null;
    }
    if (allocator != null) {
      allocator.close();
      allocator = null;
    }
    if (session != null) {
      session.close();
      session = null;
    }
  }

  private RowType inputType() {
    return new RowType(List.of("k", "v"), List.of(new BigIntType(), new BigIntType()));
  }

  private RowType outputTypeWithRank() {
    return new RowType(
        List.of("k", "v", "rn"), List.of(new BigIntType(), new BigIntType(), new BigIntType()));
  }

  private HashPartitionFunctionSpec hashSpec(List<Integer> keyChannels) {
    return new HashPartitionFunctionSpec(inputType(), keyChannels);
  }

  // The grouped TopN ranker with the row number: TopNRowNumberNode child over v ascending
  // (partitionKeys empty - the partition lives in the KeyedStateSpec), window (1, 2), the
  // partition key k.
  private StreamTopNNode groupedTopNNode() {
    return new StreamTopNNode(
        "rank-topn",
        List.of(new EmptyNode(inputType())),
        new TopNRowNumberNode(
            "rank-topn-child",
            List.of(),
            List.of(FieldAccessTypedExpr.create(new BigIntType(), "v")),
            List.of(new SortOrder(true, true)),
            null,
            2,
            List.of(new EmptyNode(inputType()))),
        hashSpec(List.of(1)),
        outputTypeWithRank(),
        true,
        true,
        10000L,
        1L,
        new KeyedStateSpec(List.of(0), List.of(new BigIntType())),
        inputType(),
        false);
  }

  private StreamRankNode rankNodeOf(StreamTopNNode ranker, RowType outputType) {
    return new StreamRankNode(
        "rank-1", List.of(new EmptyNode(inputType())), hashSpec(List.of(0)), ranker, outputType);
  }

  // The native leg of the serde round trip (the production direction): the plan JSON of both
  // TopN child shapes deserializes through the native StreamTopNNode::create - the TopN child,
  // the nested KeyedStateSpec and the three rank fields included - and the wire shape carries
  // exactly what the native side reads. The Java leg (JSON back into the Java mirror) is not
  // reachable for this node: the upstream PartitionFunctionSpec field has no polymorphic
  // deserializer and HashPartitionFunctionSpec rejects its own "constants" key - both upstream
  // mirror gaps outside this change; the native create(serialize()) field equality is pinned by
  // the velox AppendOnlyTopNRankerTest instead.
  @Test
  public void testStreamTopNNodeSerdeRoundTrip() throws Exception {
    // (1) The TopNRowNumberNode shape under outputRankNumber, with an offset window and a
    // multi-column sort specification.
    final StreamTopNNode in =
        new StreamTopNNode(
            "id-topn",
            List.of(new EmptyNode(inputType())),
            new TopNRowNumberNode(
                "id-topn-child",
                List.of(),
                List.of(
                    FieldAccessTypedExpr.create(new BigIntType(), "v"),
                    FieldAccessTypedExpr.create(new BigIntType(), "k")),
                List.of(new SortOrder(true, true), new SortOrder(false, false)),
                null,
                3,
                List.of(new EmptyNode(inputType()))),
            hashSpec(List.of(1, 0)),
            outputTypeWithRank(),
            false,
            true,
            777L,
            2L,
            new KeyedStateSpec(List.of(0), List.of(new BigIntType())),
            inputType(),
            false);
    final JsonNode tree = Serde.parseTree(Serde.toPrettyJson(in));
    Assert.assertEquals("StreamTopNNode", tree.get("name").asText());
    Assert.assertEquals("id-topn", tree.get("id").asText());
    Assert.assertEquals(777L, tree.get("cacheSize").asLong());
    Assert.assertEquals(2L, tree.get("rankStart").asLong());
    Assert.assertTrue(tree.get("outputRankNumber").asBoolean());
    Assert.assertFalse(tree.get("generateUpdateBefore").asBoolean());
    Assert.assertFalse(tree.get("firstN").asBoolean());
    // The nested spec carries the registry name the native deserializer dispatches on.
    Assert.assertEquals("KeyedStateSpec", tree.get("keyedStateSpec").get("name").asText());
    Assert.assertEquals(0, tree.get("keyedStateSpec").get("keyChannels").get(0).asInt());
    Assert.assertEquals(
        "BIGINT", tree.get("keyedStateSpec").get("keyTypes").get(0).get("type").asText());
    Assert.assertEquals(2, tree.get("inputType").get("names").size());
    final JsonNode child = tree.get("topN");
    Assert.assertEquals("TopNRowNumberNode", child.get("name").asText());
    Assert.assertEquals(3, child.get("limit").asInt());
    Assert.assertTrue(child.get("partitionKeys").isArray());
    Assert.assertEquals(0, child.get("partitionKeys").size());
    Assert.assertEquals("v", child.get("sortingKeys").get(0).get("fieldName").asText());
    Assert.assertEquals("k", child.get("sortingKeys").get(1).get("fieldName").asText());
    Assert.assertTrue(child.get("sortingOrders").get(0).get("ascending").asBoolean());
    Assert.assertTrue(child.get("sortingOrders").get(0).get("nullsFirst").asBoolean());
    Assert.assertFalse(child.get("sortingOrders").get(1).get("ascending").asBoolean());
    Assert.assertFalse(child.get("sortingOrders").get(1).get("nullsFirst").asBoolean());
    assertNativeAccepts(in);

    // (2) The TopNNode shape without the row number, a no-offset window.
    final StreamTopNNode noRankIn = noRankTopNNode("id-topn-norank", 1L, 10000L);
    final JsonNode noRankTree = Serde.parseTree(Serde.toPrettyJson(noRankIn));
    Assert.assertEquals("TopNNode", noRankTree.get("topN").get("name").asText());
    Assert.assertEquals(2, noRankTree.get("topN").get("count").asInt());
    Assert.assertFalse(noRankTree.get("topN").get("partial").asBoolean());
    Assert.assertFalse(noRankTree.get("outputRankNumber").asBoolean());
    Assert.assertEquals(1L, noRankTree.get("rankStart").asLong());
    Assert.assertEquals(10000L, noRankTree.get("cacheSize").asLong());
    assertNativeAccepts(noRankIn);
  }

  // The native side parses the plan JSON (its create consumes every key).
  private static void assertNativeAccepts(ISerializable node) throws Exception {
    try (final MemoryManager memoryManager = MemoryManager.create(AllocationListener.NOOP);
        final LocalSession session = JniApiTests.createLocalSession(memoryManager)) {
      try (ISerializableCo nativeNode = session.iSerializableOps().asCpp(node)) {
        Assert.assertNotNull(nativeNode);
      }
    }
  }

  // The TopNNode-child shape without the row number: v ascending, the given window end, the
  // partition key k.
  private StreamTopNNode noRankTopNNode(String id, Long rankStart, Long cacheSize, int count) {
    return new StreamTopNNode(
        id,
        List.of(new EmptyNode(inputType())),
        new TopNNode(
            id + "-child",
            List.of(FieldAccessTypedExpr.create(new BigIntType(), "v")),
            List.of(new SortOrder(true, true)),
            count,
            false,
            List.of(new EmptyNode(inputType()))),
        hashSpec(List.of(1)),
        inputType(),
        true,
        false,
        cacheSize,
        rankStart,
        new KeyedStateSpec(List.of(0), List.of(new BigIntType())),
        inputType(),
        false);
  }

  private StreamTopNNode noRankTopNNode(String id, Long rankStart, Long cacheSize) {
    return noRankTopNNode(id, rankStart, cacheSize, 2);
  }

  // The grouped Top1 ranker with the row number: the TopNRowNumberNode child over v ascending
  // with limit 1 and rankStart 1 - the [1,1] rank range the native planner routes to the
  // FastTop1Ranker operator - and the partition key k.
  private StreamTopNNode groupedTop1Node() {
    return new StreamTopNNode(
        "rank-top1",
        List.of(new EmptyNode(inputType())),
        new TopNRowNumberNode(
            "rank-top1-child",
            List.of(),
            List.of(FieldAccessTypedExpr.create(new BigIntType(), "v")),
            List.of(new SortOrder(true, true)),
            null,
            1,
            List.of(new EmptyNode(inputType()))),
        hashSpec(List.of(1)),
        outputTypeWithRank(),
        true,
        true,
        10000L,
        1L,
        new KeyedStateSpec(List.of(0), List.of(new BigIntType())),
        inputType(),
        false);
  }

  // The grouped FirstN ranker with the row number: the TopNRowNumberNode child over v ascending
  // with limit 2 and rankStart 1 - the (1,2) window - under the firstN flag the native planner
  // routes ahead of the range identification to the AppendOnlyFirstNRanker operator (the flag is
  // the identification result; the proctime sort key itself is a plain timestamp on this side).
  private StreamTopNNode groupedFirstNNode() {
    return new StreamTopNNode(
        "rank-firstn",
        List.of(new EmptyNode(inputType())),
        new TopNRowNumberNode(
            "rank-firstn-child",
            List.of(),
            List.of(FieldAccessTypedExpr.create(new BigIntType(), "v")),
            List.of(new SortOrder(true, true)),
            null,
            2,
            List.of(new EmptyNode(inputType()))),
        hashSpec(List.of(1)),
        outputTypeWithRank(),
        true,
        true,
        10000L,
        1L,
        new KeyedStateSpec(List.of(0), List.of(new BigIntType())),
        inputType(),
        true);
  }

  // The execution chain of the grouped FirstN shape: the first two rows of each key emit +I with
  // their arrival rank (1, 2), the third row of a key is dropped - never a -U, +U or -D, and the
  // sort-key values do not decide anything (the better row 10 arrives last and is dropped).
  @Test
  public void testGroupedFirstNExecution() throws InterruptedException {
    final StatefulRecordOutput out =
        runRankQuery(groupedFirstNNode(), new long[] {1, 1, 1, 2}, new long[] {30, 20, 10, 40});
    Assert.assertArrayEquals(new long[] {1, 1, 2}, out.keys);
    Assert.assertArrayEquals(new long[] {30, 20, 40}, out.values);
    Assert.assertArrayEquals(new long[] {1, 2, 1}, out.ranks);
    Assert.assertArrayEquals(new byte[] {0, 0, 0}, out.rowKinds);
  }

  // The firstN flag crosses to the native side with its value: a firstN node parses through the
  // native create (the flag and the plan are consistent there) and the wire carries the key.
  @Test
  public void testStreamTopNNodeFirstNSerdeRoundTrip() throws Exception {
    final StreamTopNNode in = groupedFirstNNode();
    Assert.assertTrue(in.firstN());
    final JsonNode tree = Serde.parseTree(Serde.toPrettyJson(in));
    Assert.assertTrue(tree.get("firstN").asBoolean());
    Assert.assertEquals(1L, tree.get("rankStart").asLong());
    Assert.assertEquals(2, tree.get("topN").get("limit").asInt());
    assertNativeAccepts(in);
  }

  // The execution chain: scan (ExternalStream) -> StreamRankNode{StreamTopNNode} -> the native
  // AppendOnlyTopNRanker, driven through the SerialTask harness. The grouped TopN displacement
  // chain must reach Java with the rank column and the per-row kinds.
  @Test
  public void testGroupedTopNExecution() throws InterruptedException {
    final StatefulRecordOutput out =
        runRankQuery(groupedTopNNode(), new long[] {1, 1}, new long[] {30, 20});
    Assert.assertArrayEquals(new long[] {1, 1, 1, 1}, out.keys);
    Assert.assertArrayEquals(new long[] {30, 30, 20, 30}, out.values);
    Assert.assertArrayEquals(new long[] {1, 1, 1, 2}, out.ranks);
    Assert.assertArrayEquals(new byte[] {0, 1, 2, 0}, out.rowKinds);
  }

  // The execution chain without the row number: the TopNNode child shape, the
  // eviction path over capacity (-D of the retired row, +I of the newcomer),
  // no rank column in the output.
  @Test
  public void testGroupedTopNWithoutRowNumberExecution() throws InterruptedException {
    final StatefulRecordOutput out =
        runRankQuery(
            noRankTopNNode("rank-topn-norank", 1L, 10000L),
            new long[] {1, 1, 1},
            new long[] {30, 20, 10});
    // (1,30) and (1,20) fill the window; (1,10) evicts the worst row (30).
    Assert.assertArrayEquals(new long[] {1, 1, 1, 1}, out.keys);
    Assert.assertArrayEquals(new long[] {30, 20, 30, 10}, out.values);
    Assert.assertArrayEquals(new long[] {-1, -1, -1, -1}, out.ranks);
    Assert.assertArrayEquals(new byte[] {0, 0, 3, 0}, out.rowKinds);
  }

  // The execution chain of the grouped Top1 rank range with the row number: the first row of the
  // key emits +I, the strictly better row replaces it with (-U, +U), the worse row is dropped -
  // every emitted row carries rank 1 and no -D ever appears.
  @Test
  public void testGroupedTop1Execution() throws InterruptedException {
    final StatefulRecordOutput out =
        runRankQuery(groupedTop1Node(), new long[] {1, 1, 1}, new long[] {30, 20, 40});
    Assert.assertArrayEquals(new long[] {1, 1, 1}, out.keys);
    Assert.assertArrayEquals(new long[] {30, 30, 20}, out.values);
    Assert.assertArrayEquals(new long[] {1, 1, 1}, out.ranks);
    Assert.assertArrayEquals(new byte[] {0, 1, 2}, out.rowKinds);
  }

  // The execution chain of the grouped Top1 rank range without the row number: the TopNNode
  // child with count 1 takes the same Top1 path - (-U, +U) on a replacement, never the -D/+I of
  // the TopN eviction - and the output carries no rank column.
  @Test
  public void testGroupedTop1WithoutRowNumberExecution() throws InterruptedException {
    final StatefulRecordOutput out =
        runRankQuery(
            noRankTopNNode("rank-top1-norank", 1L, 10000L, 1),
            new long[] {1, 1, 1},
            new long[] {30, 20, 40});
    Assert.assertArrayEquals(new long[] {1, 1, 1}, out.keys);
    Assert.assertArrayEquals(new long[] {30, 30, 20}, out.values);
    Assert.assertArrayEquals(new long[] {-1, -1, -1}, out.ranks);
    Assert.assertArrayEquals(new byte[] {0, 1, 2}, out.rowKinds);
  }

  // The cacheSize plan field crosses to the native side with its explicit value (the native
  // create reads the key unconditionally; the 777 round trip on the native side is pinned by the
  // velox AppendOnlyTopNRankerTest).
  @Test
  public void testStreamTopNNodeCacheSizeSerdeRoundTrip() throws Exception {
    final StreamTopNNode in =
        new StreamTopNNode(
            "id-topn-cachesize",
            List.of(new EmptyNode(inputType())),
            groupedTopNNode().getTopN(),
            hashSpec(List.of(1)),
            outputTypeWithRank(),
            true,
            true,
            777L,
            1L,
            new KeyedStateSpec(List.of(0), List.of(new BigIntType())),
            inputType(),
            false);
    Assert.assertEquals(777L, (long) in.getCacheSize());
    Assert.assertEquals(777L, Serde.parseTree(Serde.toPrettyJson(in)).get("cacheSize").asLong());
    assertNativeAccepts(in);
  }

  // The cacheSize plan field is required: the plan JSON is regenerated per task over JNI, so a
  // constructor null is a real field mismatch and fails loud instead of landing on the native
  // table.exec.rank.topn-cache-size default of 10000. The rank fields (rankStart, keyedStateSpec,
  // inputType) and the firstN flag are required the same way. A plan JSON without one of the keys
  // fails loud on the native read side (the velox AppendOnlyTopNRankerTest and
  // AppendOnlyFirstNRankerTest).
  @Test
  public void testStreamTopNNodeCacheSizeRequired() {
    Assert.assertThrows(
        NullPointerException.class,
        () ->
            new StreamTopNNode(
                "id-topn-null",
                List.of(new EmptyNode(inputType())),
                groupedTopNNode().getTopN(),
                hashSpec(List.of(1)),
                outputTypeWithRank(),
                true,
                true,
                null,
                1L,
                new KeyedStateSpec(List.of(0), List.of(new BigIntType())),
                inputType(),
                false));
    Assert.assertThrows(
        NullPointerException.class,
        () ->
            new StreamTopNNode(
                "id-topn-null-start",
                List.of(new EmptyNode(inputType())),
                groupedTopNNode().getTopN(),
                hashSpec(List.of(1)),
                outputTypeWithRank(),
                true,
                true,
                10000L,
                null,
                new KeyedStateSpec(List.of(0), List.of(new BigIntType())),
                inputType(),
                false));
    Assert.assertThrows(
        NullPointerException.class,
        () ->
            new StreamTopNNode(
                "id-topn-null-spec",
                List.of(new EmptyNode(inputType())),
                groupedTopNNode().getTopN(),
                hashSpec(List.of(1)),
                outputTypeWithRank(),
                true,
                true,
                10000L,
                1L,
                null,
                inputType(),
                false));
    Assert.assertThrows(
        NullPointerException.class,
        () ->
            new StreamTopNNode(
                "id-topn-null-input",
                List.of(new EmptyNode(inputType())),
                groupedTopNNode().getTopN(),
                hashSpec(List.of(1)),
                outputTypeWithRank(),
                true,
                true,
                10000L,
                1L,
                new KeyedStateSpec(List.of(0), List.of(new BigIntType())),
                null,
                false));
    Assert.assertThrows(
        NullPointerException.class,
        () ->
            new StreamTopNNode(
                "id-topn-null-firstn",
                List.of(new EmptyNode(inputType())),
                groupedTopNNode().getTopN(),
                hashSpec(List.of(1)),
                outputTypeWithRank(),
                true,
                true,
                10000L,
                1L,
                new KeyedStateSpec(List.of(0), List.of(new BigIntType())),
                inputType(),
                null));
  }

  // The KeyGroupPartitionFunctionSpec mirror (upstream shape): fields
  // survive the Java -> C++ -> Java round trip; the routing-equality
  // anchor is the native StreamPartitionTest
  // (keyGroupRoutingMatchesStateOwnership).
  @Test
  public void testKeyGroupPartitionFunctionSpecSerdeRoundTrip() {
    final KeyGroupPartitionFunctionSpec in =
        new KeyGroupPartitionFunctionSpec(inputType(), List.of(0), 128);
    final Object out = SerdeTests.testISerializableRoundTrip(in).getObj();
    Assert.assertTrue(out instanceof KeyGroupPartitionFunctionSpec);
    final KeyGroupPartitionFunctionSpec spec = (KeyGroupPartitionFunctionSpec) out;
    Assert.assertEquals(List.of(0), spec.getKeyChannels());
    // Upstream's KeyGroupPartitionFunctionSpec#getMaxParallelism returns the
    // boxed Integer; cast the literal to Object so assertEquals resolves to
    // the (Object, Object) overload instead of turning ambiguous.
    Assert.assertEquals((Object) 128, spec.getMaxParallelism());
    Assert.assertEquals(2, spec.getInputType().size());
  }

  // The KeyedStateBackendParameters mirror (the upstream 3-field form): the
  // parameters only ever cross JNI Java -> C++ in the production direction;
  // the C++ create accepts the JSON.
  @Test
  public void testKeyedStateBackendParametersSerdeRoundTrip() throws Exception {
    final KeyedStateBackendParameters in = new KeyedStateBackendParameters("job", "op", 0);
    final JsonNode json = Serde.parseTree(Serde.toPrettyJson(in));
    Assert.assertEquals("KeyedStateBackendParameters", json.get("name").asText());
    Assert.assertEquals("job", json.get("jobId").asText());
    Assert.assertEquals("op", json.get("operatorId").asText());
    Assert.assertEquals(0, json.get("stateBackendType").asInt());

    // The C++ side accepts the same JSON (its create consumes these keys).
    try (final MemoryManager memoryManager = MemoryManager.create(AllocationListener.NOOP);
        final LocalSession session = JniApiTests.createLocalSession(memoryManager)) {
      try (ISerializableCo unused = session.iSerializableOps().asCpp(in)) {
        // Non-null: the native create parsed the JSON.
        Assert.assertNotNull(unused);
      }
    }
  }

  private static final class StatefulRecordOutput {
    final long[] keys;
    final long[] values;
    final long[] ranks;
    final byte[] rowKinds;

    StatefulRecordOutput(long[] keys, long[] values, long[] ranks, byte[] rowKinds) {
      this.keys = keys;
      this.values = values;
      this.ranks = ranks;
      this.rowKinds = rowKinds;
    }
  }

  private StatefulRecordOutput runRankQuery(StreamTopNNode ranker, long[] keys, long[] values)
      throws InterruptedException {
    final boolean withRank = ranker.outputRankNumber();
    final StreamRankNode rankNode =
        rankNodeOf(ranker, withRank ? outputTypeWithRank() : inputType());
    final TableScanNode scanNode =
        new TableScanNode(
            "scan-1", inputType(), new ExternalStreamTableHandle(CONNECTOR_ID), List.of());
    final StatefulPlanNode rankPlan = new StatefulPlanNode(rankNode.getId(), rankNode);
    final StatefulPlanNode root = new StatefulPlanNode(scanNode.getId(), scanNode);
    root.addTarget(rankPlan);
    final Query query = new Query(root, Config.empty(), ConnectorConfig.empty());
    final SerialTask serialTask = session.queryOps().execute(query);
    this.task = serialTask;
    serialTask.initializeState(0, null);
    final ExternalStreams.BlockingQueue queue = session.externalStreamOps().newBlockingQueue();
    final ConnectorSplit split = new ExternalStreamConnectorSplit(CONNECTOR_ID, queue.id());
    serialTask.addSplit(scanNode.getId(), split);
    serialTask.noMoreSplits(scanNode.getId());
    final RowVector inputVector = makeInputVector(keys, values);
    queue.put(inputVector);
    serialTask.waitFor();
    Assert.assertEquals(UpIterator.State.AVAILABLE, serialTask.advance());
    final StatefulElement element = serialTask.statefulGet();
    Assert.assertTrue(element.isRecord());
    final io.github.zhztheplayer.velox4j.stateful.StatefulRecord record = element.asRecord();
    try {
      return readOutput(record.getRowVector(), withRank);
    } finally {
      record.close();
      inputVector.close();
    }
  }

  private RowVector makeInputVector(long[] keys, long[] values) {
    final BigIntVector keyVector = new BigIntVector("k", allocator);
    keyVector.allocateNew(keys.length);
    final BigIntVector valueVector = new BigIntVector("v", allocator);
    valueVector.allocateNew(values.length);
    for (int i = 0; i < keys.length; i++) {
      keyVector.setSafe(i, keys[i]);
      valueVector.setSafe(i, values[i]);
    }
    keyVector.setValueCount(keys.length);
    valueVector.setValueCount(values.length);
    final RowVector rv =
        session.arrowOps().fromArrowTable(allocator, new Table(List.of(keyVector, valueVector)));
    keyVector.close();
    valueVector.close();
    return rv;
  }

  private StatefulRecordOutput readOutput(RowVector rv, boolean withRank) {
    final FieldVector structVector = Arrow.toArrowVector(allocator, rv);
    try {
      final BigIntVector kVector = (BigIntVector) findChild(structVector, "k");
      final BigIntVector vVector = (BigIntVector) findChild(structVector, "v");
      final BigIntVector rnVector = withRank ? (BigIntVector) findChild(structVector, "rn") : null;
      final TinyIntVector kindVector =
          (TinyIntVector) findChild(structVector, ROW_KIND_COLUMN_NAME);
      final int rows = vVector.getValueCount();
      final long[] keys = new long[rows];
      final long[] values = new long[rows];
      final long[] ranks = new long[rows];
      final byte[] kinds = new byte[rows];
      for (int i = 0; i < rows; i++) {
        keys[i] = kVector.get(i);
        values[i] = vVector.get(i);
        ranks[i] = withRank ? rnVector.get(i) : -1L;
        kinds[i] = kindVector.get(i);
      }
      return new StatefulRecordOutput(keys, values, ranks, kinds);
    } finally {
      structVector.close();
    }
  }

  private static FieldVector findChild(FieldVector structVector, String name) {
    for (FieldVector child : structVector.getChildrenFromFields()) {
      if (name.equals(child.getField().getName())) {
        return child;
      }
    }
    throw new IllegalArgumentException("child not found: " + name);
  }
}
