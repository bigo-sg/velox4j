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

import java.util.List;

import org.apache.arrow.memory.RootAllocator;
import org.apache.arrow.vector.BigIntVector;
import org.apache.arrow.vector.IntVector;
import org.apache.arrow.vector.table.Table;
import org.junit.After;
import org.junit.AfterClass;
import org.junit.Assert;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;
import org.junit.runner.RunWith;

import io.github.zhztheplayer.velox4j.Velox4j;
import io.github.zhztheplayer.velox4j.config.Config;
import io.github.zhztheplayer.velox4j.config.ConnectorConfig;
import io.github.zhztheplayer.velox4j.connector.ExternalStreamConnectorSplit;
import io.github.zhztheplayer.velox4j.connector.ExternalStreamTableHandle;
import io.github.zhztheplayer.velox4j.connector.ExternalStreams;
import io.github.zhztheplayer.velox4j.data.RowVector;
import io.github.zhztheplayer.velox4j.expression.FieldAccessTypedExpr;
import io.github.zhztheplayer.velox4j.iterator.UpIterator;
import io.github.zhztheplayer.velox4j.memory.AllocationListener;
import io.github.zhztheplayer.velox4j.memory.MemoryManager;
import io.github.zhztheplayer.velox4j.plan.EmptyNode;
import io.github.zhztheplayer.velox4j.plan.ProjectNode;
import io.github.zhztheplayer.velox4j.plan.StatefulPlanNode;
import io.github.zhztheplayer.velox4j.plan.TableScanNode;
import io.github.zhztheplayer.velox4j.plan.WatermarkAssignerNode;
import io.github.zhztheplayer.velox4j.query.Query;
import io.github.zhztheplayer.velox4j.query.SerialTask;
import io.github.zhztheplayer.velox4j.session.Session;
import io.github.zhztheplayer.velox4j.test.AutoCloseNativeResources;
import io.github.zhztheplayer.velox4j.test.Velox4jTests;
import io.github.zhztheplayer.velox4j.type.BigIntType;
import io.github.zhztheplayer.velox4j.type.IntegerType;
import io.github.zhztheplayer.velox4j.type.RowType;

/**
 * Covers the idle-status transition that gluten-flink relies on: while the
 * ExternalStream source is blocked, {@code advance()} must still surface a
 * pending {@link StatefulWatermarkStatus} emitted by WatermarkAssigner.
 */
@RunWith(AutoCloseNativeResources.class)
public class WatermarkAssignerIdleTest {
  private static final String CONNECTOR_ID = "connector-external-stream";
  private static final String SCAN_ID = "scan-1";
  private static final String ASSIGNER_ID = "assigner-1";
  private static final long IDLE_TIMEOUT_MS = 100L;
  private static final long WATERMARK_INTERVAL_MS = 50L;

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

  @Test
  public void testIdleStatusDuringBlockedAdvance() throws Exception {
    RowType inputType =
        new RowType(List.of("id", "ts"), List.of(new IntegerType(), new BigIntType()));

    ProjectNode watermarkProject =
        new ProjectNode(
            "project-1",
            List.of(new EmptyNode(inputType)),
            List.of("TIMESTAMP"),
            List.of(FieldAccessTypedExpr.create(new BigIntType(), "ts")));

    WatermarkAssignerNode assignerNode =
        new WatermarkAssignerNode(
            ASSIGNER_ID,
            null,
            watermarkProject,
            IDLE_TIMEOUT_MS,
            1,
            WATERMARK_INTERVAL_MS);

    TableScanNode scanNode =
        new TableScanNode(
            SCAN_ID, inputType, new ExternalStreamTableHandle(CONNECTOR_ID), List.of());
    StatefulPlanNode scanPlan = new StatefulPlanNode(SCAN_ID, scanNode);
    scanPlan.addTarget(new StatefulPlanNode(ASSIGNER_ID, assignerNode));

    Query query = new Query(scanPlan, Config.empty(), ConnectorConfig.empty());
    SerialTask task = session.queryOps().execute(query);
    this.task = task;
    ExternalStreams.BlockingQueue queue = session.externalStreamOps().newBlockingQueue();
    task.addSplit(SCAN_ID, new ExternalStreamConnectorSplit(CONNECTOR_ID, queue.id()));
    task.noMoreSplits(SCAN_ID);

    RowVector input = makeInputRow(1, 1000L);
    queue.put(input);
    drainUntilBlocked(task);
    input.close();

    Assert.assertEquals(UpIterator.State.BLOCKED, task.advance());

    Thread.sleep(IDLE_TIMEOUT_MS * 2);

    // Blocked advance must still return the idle WatermarkStatus (not crash).
    Assert.assertEquals(UpIterator.State.AVAILABLE, task.advance());
    StatefulElement idleElement = task.statefulGet();
    try {
      Assert.assertTrue(idleElement.isWatermarkStatus());
      Assert.assertTrue(idleElement.asWatermarkStatus().isIdle());
    } finally {
      idleElement.close();
    }

    RowVector resume = makeInputRow(2, 2000L);
    queue.put(resume);
    boolean sawActive = false;
    boolean sawRecord = false;
    for (int i = 0; i < 8; i++) {
      UpIterator.State state = task.advance();
      if (state != UpIterator.State.AVAILABLE) {
        break;
      }
      StatefulElement element = task.statefulGet();
      try {
        if (element.isWatermarkStatus() && !element.asWatermarkStatus().isIdle()) {
          sawActive = true;
        }
        if (element.isRecord()) {
          sawRecord = true;
        }
      } finally {
        element.close();
      }
    }
    resume.close();
    Assert.assertTrue("expected ACTIVE after idle→active transition", sawActive);
    Assert.assertTrue("expected record after resume input", sawRecord);
  }

  private static void drainUntilBlocked(SerialTask task) {
    while (true) {
      UpIterator.State state = task.advance();
      if (state != UpIterator.State.AVAILABLE) {
        Assert.assertEquals(UpIterator.State.BLOCKED, state);
        return;
      }
      task.statefulGet().close();
    }
  }

  private RowVector makeInputRow(int id, long ts) {
    IntVector idVector = new IntVector("id", allocator);
    BigIntVector tsVector = new BigIntVector("ts", allocator);
    idVector.allocateNew(1);
    tsVector.allocateNew(1);
    idVector.setSafe(0, id);
    tsVector.setSafe(0, ts);
    idVector.setValueCount(1);
    tsVector.setValueCount(1);
    RowVector rv =
        session.arrowOps().fromArrowTable(allocator, new Table(List.of(idVector, tsVector)));
    idVector.close();
    tsVector.close();
    return rv;
  }
}
