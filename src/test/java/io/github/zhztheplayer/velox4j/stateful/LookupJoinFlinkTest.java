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
package io.github.zhztheplayer.velox4j.stateful;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.apache.arrow.memory.RootAllocator;
import org.apache.arrow.vector.BigIntVector;
import org.apache.arrow.vector.FieldVector;
import org.apache.arrow.vector.VarCharVector;
import org.apache.arrow.vector.table.Table;
import org.junit.After;
import org.junit.AfterClass;
import org.junit.Assert;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;
import org.junit.runner.RunWith;

import io.github.zhztheplayer.velox4j.Velox4j;
import io.github.zhztheplayer.velox4j.arrow.Arrow;
import io.github.zhztheplayer.velox4j.config.Config;
import io.github.zhztheplayer.velox4j.config.ConnectorConfig;
import io.github.zhztheplayer.velox4j.connector.Assignment;
import io.github.zhztheplayer.velox4j.connector.ExternalStreamConnectorSplit;
import io.github.zhztheplayer.velox4j.connector.ExternalStreamTableHandle;
import io.github.zhztheplayer.velox4j.connector.ExternalStreams;
import io.github.zhztheplayer.velox4j.connector.LookupCsvColumnHandle;
import io.github.zhztheplayer.velox4j.connector.LookupCsvTableHandle;
import io.github.zhztheplayer.velox4j.data.RowVector;
import io.github.zhztheplayer.velox4j.expression.FieldAccessTypedExpr;
import io.github.zhztheplayer.velox4j.iterator.UpIterator;
import io.github.zhztheplayer.velox4j.jni.JniApiTests;
import io.github.zhztheplayer.velox4j.jni.LocalSession;
import io.github.zhztheplayer.velox4j.join.JoinType;
import io.github.zhztheplayer.velox4j.memory.AllocationListener;
import io.github.zhztheplayer.velox4j.memory.MemoryManager;
import io.github.zhztheplayer.velox4j.plan.IndexLookupJoinNode;
import io.github.zhztheplayer.velox4j.plan.StatefulPlanNode;
import io.github.zhztheplayer.velox4j.plan.TableScanNode;
import io.github.zhztheplayer.velox4j.query.Query;
import io.github.zhztheplayer.velox4j.query.SerialTask;
import io.github.zhztheplayer.velox4j.serde.Serde;
import io.github.zhztheplayer.velox4j.serializable.ISerializable;
import io.github.zhztheplayer.velox4j.serializable.ISerializableCo;
import io.github.zhztheplayer.velox4j.session.Session;
import io.github.zhztheplayer.velox4j.test.AutoCloseNativeResources;
import io.github.zhztheplayer.velox4j.test.Velox4jTests;
import io.github.zhztheplayer.velox4j.type.BigIntType;
import io.github.zhztheplayer.velox4j.type.RowType;
import io.github.zhztheplayer.velox4j.type.Type;
import io.github.zhztheplayer.velox4j.type.VarCharType;

/**
 * The lookup join over the native CSV index source, planned from Java the way gluten-flink wires a
 * one-input operator: an external-stream scan feeds an {@link IndexLookupJoinNode} whose lookup
 * side is a table scan over a {@link LookupCsvTableHandle}, both wrapped in {@link
 * StatefulPlanNode}s.
 */
@RunWith(AutoCloseNativeResources.class)
public class LookupJoinFlinkTest {
  private static final String STREAM_CONNECTOR_ID = "connector-external-stream";
  private static final String LOOKUP_CONNECTOR_ID = "connector-lookup-csv";
  private static final String PROBE_ID = "probe";
  private static final String LOOKUP_ID = "lookup";
  private static final String JOIN_ID = "join";

  private static final RowType PROBE_TYPE =
      new RowType(List.of("k", "name"), List.of(new BigIntType(), new VarCharType()));
  private static final RowType BIGINT_TABLE =
      new RowType(List.of("key", "v"), List.of(new BigIntType(), new BigIntType()));
  // The join output is the probe columns followed by the table columns.
  private static final RowType JOIN_OUTPUT_TYPE =
      new RowType(
          List.of("k", "name", "key", "v"),
          List.of(new BigIntType(), new VarCharType(), new BigIntType(), new BigIntType()));

  private static MemoryManager memoryManager;
  private Session session;
  private RootAllocator allocator;
  private SerialTask task;
  private final List<Path> tempFiles = new ArrayList<>();

  @BeforeClass
  public static void beforeClass() {
    Velox4jTests.ensureInitializedForFlink();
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
  public void tearDown() throws Exception {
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
    for (Path file : tempFiles) {
      Files.deleteIfExists(file);
    }
    tempFiles.clear();
  }

  // The plan node goes through the native serde: Java writes the JSON velox reads, velox rebuilds
  // the plan and hands its JSON back. The lookup join carries no filter and no extra condition,
  // and the lookup handles are written under their registry names. The assignments of a table
  // scan live in an unordered map on the native side, so their order is not part of the contract
  // and the two JSON trees are compared with the assignments sorted.
  @Test
  public void testPlanNodeSerdeRoundTripThroughNative() throws Exception {
    final Path csv = writeCsv("velox4j-lookup-serde", "1,10\n");
    final IndexLookupJoinNode join = joinNode(csv, false, BIGINT_TABLE);
    final StatefulPlanNode plan = new StatefulPlanNode(JOIN_ID, join);
    final String json = Serde.toPrettyJson(plan);
    Assert.assertEquals("StatefulPlanNode", Serde.parseTree(json).get("name").asText());
    final JsonNode joinJson = Serde.parseTree(json).get("node");
    Assert.assertEquals("IndexLookupJoinNode", joinJson.get("name").asText());
    Assert.assertFalse("the lookup join has no filter", joinJson.has("filter"));
    Assert.assertFalse("the lookup join has no extra condition", joinJson.has("joinConditions"));
    final JsonNode lookupJson = joinJson.get("sources").get(1);
    Assert.assertEquals("LookupCsvTableHandle", lookupJson.get("tableHandle").get("name").asText());
    Assert.assertEquals(
        "LookupCsvColumnHandle",
        lookupJson.get("assignments").get(0).get("columnHandle").get("name").asText());

    final ISerializable nativePlan;
    try (MemoryManager nativeMemoryManager = MemoryManager.create(AllocationListener.NOOP);
        LocalSession nativeSession = JniApiTests.createLocalSession(nativeMemoryManager);
        ISerializableCo nativePlanHandle = nativeSession.iSerializableOps().asCpp(plan)) {
      nativePlan = nativePlanHandle.asJava();
    }
    Assert.assertTrue(nativePlan instanceof StatefulPlanNode);
    final JsonNode restored = Serde.parseTree(Serde.toPrettyJson(nativePlan));
    Assert.assertEquals(normalize(Serde.parseTree(json)), normalize(restored));
  }

  // Returns 'plan' in a comparable form: every table scan's assignments sorted by name (the
  // native side keeps them in an unordered map, so their order is not part of the contract) and
  // an empty target list written explicitly (the native side always writes it, Java omits it).
  private static JsonNode normalize(JsonNode plan) {
    final JsonNode copy = plan.deepCopy();
    sortAssignmentsInPlace(copy);
    return copy;
  }

  private static void sortAssignmentsInPlace(JsonNode node) {
    if (node.isObject()) {
      final ObjectNode object = (ObjectNode) node;
      if ("StatefulPlanNode".equals(object.path("name").asText(null)) && !object.has("targets")) {
        object.set("targets", object.arrayNode());
      }
      final JsonNode assignments = object.get("assignments");
      if (assignments != null && assignments.isArray()) {
        final List<JsonNode> sorted = new ArrayList<>();
        assignments.forEach(sorted::add);
        sorted.sort(Comparator.comparing(assignment -> assignment.get("assign").asText()));
        final ArrayNode ordered = object.arrayNode();
        sorted.forEach(ordered::add);
        object.set("assignments", ordered);
      }
      object.forEach(LookupJoinFlinkTest::sortAssignmentsInPlace);
    } else if (node.isArray()) {
      node.forEach(LookupJoinFlinkTest::sortAssignmentsInPlace);
    }
  }

  // The inner join over a BIGINT key: the output follows the probe order, every match of one
  // probe row is one output row in file order, a miss and a null probe key produce nothing, and
  // the probe columns of each output row are that probe row's own values. The output is the probe
  // columns followed by the table columns.
  @Test
  public void testInnerJoinKeepsProbeOrderAndDropsMissesAndNullKeys() throws Exception {
    final Path csv = writeCsv("velox4j-lookup-join", "1,10\n2,20\n1,11\n3,30\n");
    final IndexLookupJoinNode join = joinNode(csv, false, BIGINT_TABLE);
    runJoin(
        join,
        probeVector(
            new Long[] {2L, null, 7L, 1L, 2L},
            new String[] {"two", null, "seven", "one", "two-again"}));

    Assert.assertEquals(
        List.of("2, two, 2, 20", "1, one, 1, 10", "1, one, 1, 11", "2, two-again, 2, 20"),
        drainOutput(JOIN_OUTPUT_TYPE));
  }

  // A header line and a VARCHAR lookup column, with the lookup key column read back as an output
  // column as well: the output is the probe column followed by the two table columns.
  @Test
  public void testHeaderAndVarcharLookupValues() throws Exception {
    final Path csv = writeCsv("velox4j-lookup-varchar", "key,name\n1,alice\n2,bob\n");
    final IndexLookupJoinNode join =
        joinNode(
            csv,
            true,
            new RowType(List.of("key", "name"), List.of(new BigIntType(), new VarCharType())));
    runJoin(join, probeVector(new Long[] {2L, 3L, 1L}, new String[] {"x", "y", "z"}));

    Assert.assertEquals(
        List.of("2, x, 2, bob", "1, z, 1, alice"),
        drainOutput(
            new RowType(
                List.of("k", "name", "key", "name0"),
                List.of(
                    new BigIntType(), new VarCharType(), new BigIntType(), new VarCharType()))));
  }

  // A table file with CRLF line endings and no line break after the last record: the trailing
  // carriage return of that record is the line ending, not part of the last field (keeping it
  // would make the last field unparseable).
  @Test
  public void testCrlfTableWithoutFinalLineBreak() throws Exception {
    final Path csv = writeCsv("velox4j-lookup-crlf", "1,10\r\n2,20\r\n1,11\r");
    final IndexLookupJoinNode join = joinNode(csv, false, BIGINT_TABLE);
    runJoin(join, probeVector(new Long[] {1L, 2L}, new String[] {"one", "two"}));

    Assert.assertEquals(
        List.of("1, one, 1, 10", "1, one, 1, 11", "2, two, 2, 20"), drainOutput(JOIN_OUTPUT_TYPE));
  }

  // The feeding pattern of gluten-flink: one probe row per batch, each put followed by a drain
  // of everything the task has to offer. Thousands of such batches keep producing output; the
  // result of a drain is complete before the next row is fed.
  @Test
  public void testSingleRowBatchesKeepProducingOutput() throws Exception {
    final Path csv = writeCsv("velox4j-lookup-single-row", "1,10\n2,20\n1,11\n");
    final IndexLookupJoinNode join = joinNode(csv, false, BIGINT_TABLE);
    final StatefulPlanNode plan =
        new StatefulPlanNode(
            PROBE_ID,
            new TableScanNode(
                PROBE_ID,
                PROBE_TYPE,
                new ExternalStreamTableHandle(STREAM_CONNECTOR_ID),
                List.of()));
    plan.addTarget(new StatefulPlanNode(JOIN_ID, join));
    task = session.queryOps().execute(new Query(plan, Config.empty(), ConnectorConfig.empty()));
    final ExternalStreams.BlockingQueue queue = session.externalStreamOps().newBlockingQueue();
    task.addSplit(PROBE_ID, new ExternalStreamConnectorSplit(STREAM_CONNECTOR_ID, queue.id()));
    task.noMoreSplits(PROBE_ID);

    final int batches = 3000;
    int rows = 0;
    for (int i = 0; i < batches; ++i) {
      final RowVector probe =
          probeVector(new Long[] {(long) (i % 3) + 1}, new String[] {"row-" + i});
      queue.put(probe);
      probe.close();
      int drained = 0;
      while (task.advance() == UpIterator.State.AVAILABLE) {
        final StatefulElement element = task.statefulGet();
        try {
          Assert.assertTrue(element.isRecord());
          drained += element.asRecord().getRowVector().getSize();
        } finally {
          element.close();
        }
      }
      // key 1 has two matches, key 2 one, key 3 none.
      Assert.assertEquals(i % 3 == 0 ? 2 : i % 3 == 1 ? 1 : 0, drained);
      rows += drained;
    }
    Assert.assertEquals(3000, rows);
  }

  @Test
  public void testFinalProbeDrainsAllMatchesWithoutAnotherInput() throws Exception {
    final StringBuilder data = new StringBuilder();
    final List<String> expected = new ArrayList<>();
    for (int i = 0; i < 10001; i++) {
      data.append("1,").append(i).append('\n');
      expected.add("1, one, 1, " + i);
    }
    final Path csv = writeCsv("velox4j-lookup-fanout", data.toString());
    runJoin(joinNode(csv, false, BIGINT_TABLE), probeVector(new Long[] {1L}, new String[] {"one"}));
    Assert.assertEquals(expected, drainOutput(JOIN_OUTPUT_TYPE));
    Assert.assertEquals(UpIterator.State.BLOCKED, task.advance());
  }

  // A header line and a single data row, probed with one row: the row is served.
  @Test
  public void testHeaderWithSingleDataRow() throws Exception {
    final Path csv = writeCsv("velox4j-lookup-header-one", "key,value\n7,seven\n");
    final IndexLookupJoinNode join =
        joinNode(
            csv,
            true,
            new RowType(List.of("key", "value"), List.of(new BigIntType(), new VarCharType())));
    runJoin(join, probeVector(new Long[] {7L}, new String[] {"x"}));
    Assert.assertEquals(List.of("7, x, 7, seven"), drainOutput(JOIN_OUTPUT_TYPE));
  }

  // An empty probe queue is the idle poll gluten-flink issues: the task stays blocked and the
  // lookup join neither finishes nor fails.
  @Test
  public void testEmptyProbeKeepsTaskBlocked() throws Exception {
    final Path csv = writeCsv("velox4j-lookup-empty", "1,10\n");
    runJoin(joinNode(csv, false, BIGINT_TABLE), null);
    Assert.assertEquals(UpIterator.State.BLOCKED, task.advance());
    Assert.assertEquals(UpIterator.State.BLOCKED, task.advance());
  }

  // Builds the lookup join over 'csv': the probe side is the external-stream scan of
  // PROBE_TYPE keyed on 'k', the lookup side is the CSV table scan keyed on 'key', and the output
  // is the probe columns followed by the table columns. The native join matches its output columns
  // to the lookup scan by name, so a table column whose name collides with a probe column is
  // renamed in the scan (a numeric suffix) and its column handle names the table column; the
  // column order stays the one Flink's lookup join output has.
  private IndexLookupJoinNode joinNode(Path csv, boolean hasHeader, RowType tableType) {
    final List<String> outputNames = new ArrayList<>(PROBE_TYPE.getNames());
    final List<Type> outputTypes = new ArrayList<>(PROBE_TYPE.getChildren());
    final List<String> scanNames = new ArrayList<>();
    final List<Assignment> assignments = new ArrayList<>();
    for (int i = 0; i < tableType.getNames().size(); i++) {
      final String tableColumn = tableType.getNames().get(i);
      String scanName = tableColumn;
      for (int suffix = 0; outputNames.contains(scanName); ++suffix) {
        scanName = tableColumn + suffix;
      }
      scanNames.add(scanName);
      assignments.add(
          new Assignment(
              scanName, new LookupCsvColumnHandle(tableColumn, tableType.getChildren().get(i))));
      outputNames.add(scanName);
      outputTypes.add(tableType.getChildren().get(i));
    }
    final RowType lookupScanType = new RowType(scanNames, tableType.getChildren());
    final TableScanNode lookup =
        new TableScanNode(
            LOOKUP_ID,
            lookupScanType,
            new LookupCsvTableHandle(
                LOOKUP_CONNECTOR_ID, csv.toString(), tableType, "key", hasHeader),
            assignments);
    final TableScanNode probe =
        new TableScanNode(
            PROBE_ID, PROBE_TYPE, new ExternalStreamTableHandle(STREAM_CONNECTOR_ID), List.of());
    return new IndexLookupJoinNode(
        JOIN_ID,
        JoinType.INNER,
        List.of(FieldAccessTypedExpr.create(new BigIntType(), "k")),
        List.of(
            FieldAccessTypedExpr.create(
                new BigIntType(), scanNames.get(tableType.getNames().indexOf("key")))),
        List.of(probe, lookup),
        new RowType(outputNames, outputTypes));
  }

  // Runs the join as gluten-flink does: the stateful plan of the operator is the target of an
  // external-stream scan, whose queue receives the probe batches.
  private void runJoin(IndexLookupJoinNode join, RowVector probeVector) throws Exception {
    final StatefulPlanNode plan =
        new StatefulPlanNode(
            PROBE_ID,
            new TableScanNode(
                PROBE_ID,
                PROBE_TYPE,
                new ExternalStreamTableHandle(STREAM_CONNECTOR_ID),
                List.of()));
    plan.addTarget(new StatefulPlanNode(JOIN_ID, join));
    final Query query = new Query(plan, Config.empty(), ConnectorConfig.empty());
    task = session.queryOps().execute(query);
    final ExternalStreams.BlockingQueue queue = session.externalStreamOps().newBlockingQueue();
    task.addSplit(PROBE_ID, new ExternalStreamConnectorSplit(STREAM_CONNECTOR_ID, queue.id()));
    task.noMoreSplits(PROBE_ID);
    if (probeVector != null) {
      queue.put(probeVector);
      probeVector.close();
    }
  }

  // Drains the task until it is blocked or finished, so every output batch is
  // collected, and renders the rows as strings: one string per row, the
  // columns in the output order. Everything native is released before
  // returning.
  private List<String> drainOutput(RowType outputType) {
    final List<String> rows = new ArrayList<>();
    int batches = 0;
    while (true) {
      final UpIterator.State state = task.advance();
      if (state != UpIterator.State.AVAILABLE) {
        Assert.assertTrue(
            "the drained task is blocked or finished, not " + state,
            state == UpIterator.State.BLOCKED || state == UpIterator.State.FINISHED);
        break;
      }
      batches++;
      rows.addAll(readBatch(outputType));
    }
    Assert.assertTrue("the task produced at least one batch", batches > 0);
    return rows;
  }

  // Reads the pending output batch of the task as one string per row.
  private List<String> readBatch(RowType outputType) {
    final StatefulElement element = task.statefulGet();
    FieldVector struct = null;
    try {
      Assert.assertTrue(element.isRecord());
      struct = Arrow.toArrowVector(allocator, element.asRecord().getRowVector());
      final List<FieldVector> children = struct.getChildrenFromFields();
      final List<String> rows = new ArrayList<>();
      for (int row = 0; row < struct.getValueCount(); row++) {
        final StringBuilder line = new StringBuilder();
        for (int i = 0; i < outputType.getNames().size(); i++) {
          line.append(i == 0 ? "" : ", ").append(render(children.get(i), row));
        }
        rows.add(line.toString());
      }
      return rows;
    } finally {
      if (struct != null) {
        struct.close();
      }
      element.close();
    }
  }

  private static String render(FieldVector vector, int row) {
    if (vector.isNull(row)) {
      return "null";
    }
    if (vector instanceof BigIntVector) {
      return Long.toString(((BigIntVector) vector).get(row));
    }
    if (vector instanceof VarCharVector) {
      return new String(((VarCharVector) vector).get(row), StandardCharsets.UTF_8);
    }
    throw new IllegalStateException("unexpected column type " + vector.getClass());
  }

  private Path writeCsv(String prefix, String content) throws Exception {
    final Path path = Files.createTempFile(prefix, ".csv");
    Files.write(path, content.getBytes(StandardCharsets.UTF_8));
    tempFiles.add(path);
    return path;
  }

  private RowVector probeVector(Long[] keys, String[] names) {
    final BigIntVector keyVector = new BigIntVector("k", allocator);
    final VarCharVector nameVector = new VarCharVector("name", allocator);
    try {
      keyVector.allocateNew(keys.length);
      for (int i = 0; i < keys.length; i++) {
        if (keys[i] != null) {
          keyVector.setSafe(i, keys[i]);
        } else {
          keyVector.setNull(i);
        }
      }
      keyVector.setValueCount(keys.length);
      nameVector.allocateNew(names.length);
      for (int i = 0; i < names.length; i++) {
        if (names[i] != null) {
          nameVector.setSafe(i, names[i].getBytes(StandardCharsets.UTF_8));
        } else {
          nameVector.setNull(i);
        }
      }
      nameVector.setValueCount(names.length);
      // The imported row vector copies into velox memory; the Arrow buffers
      // are released on every path, including a failed import.
      return session
          .arrowOps()
          .fromArrowTable(allocator, new Table(List.of(keyVector, nameVector)));
    } finally {
      keyVector.close();
      nameVector.close();
    }
  }
}
