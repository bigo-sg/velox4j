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
import org.junit.Assert;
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
 * Covers closing a stateful task whose outputs are still queued natively, the state the drain loop
 * of an embedding layer is left in when a downstream operator throws: the task must be released, so
 * that closing the memory manager afterwards does not abort the process.
 */
@RunWith(AutoCloseNativeResources.class)
public class StatefulSerialTaskTeardownTest {
  private static final String CONNECTOR_ID = "connector-external-stream";
  private static final String SCAN_ID = "scan-1";
  private static final String ASSIGNER_ID = "assigner-1";
  private static final long IDLE_TIMEOUT_MS = 100L;
  private static final long WATERMARK_INTERVAL_MS = 50L;

  @BeforeClass
  public static void beforeClass() {
    Velox4jTests.ensureInitialized();
  }

  @Test
  public void testCloseWithOutputsStillQueuedReleasesTask() throws Exception {
    try (MemoryManager memoryManager = MemoryManager.create(AllocationListener.NOOP);
        Session session = Velox4j.newSession(memoryManager);
        RootAllocator allocator = new RootAllocator()) {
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
              ASSIGNER_ID, null, watermarkProject, IDLE_TIMEOUT_MS, 1, WATERMARK_INTERVAL_MS);
      TableScanNode scanNode =
          new TableScanNode(
              SCAN_ID, inputType, new ExternalStreamTableHandle(CONNECTOR_ID), List.of());
      StatefulPlanNode scanPlan = new StatefulPlanNode(SCAN_ID, scanNode);
      scanPlan.addTarget(new StatefulPlanNode(ASSIGNER_ID, assignerNode));
      Query query = new Query(scanPlan, Config.empty(), ConnectorConfig.empty());
      SerialTask task = session.queryOps().execute(query);
      ExternalStreams.BlockingQueue queue = session.externalStreamOps().newBlockingQueue();
      task.addSplit(SCAN_ID, new ExternalStreamConnectorSplit(CONNECTOR_ID, queue.id()));
      task.noMoreSplits(SCAN_ID);

      RowVector input = makeInputRow(session, allocator, 1, 1000L);
      queue.put(input);
      drainUntilBlocked(task);
      input.close();

      Thread.sleep(IDLE_TIMEOUT_MS * 2);
      Assert.assertEquals(UpIterator.State.AVAILABLE, task.advance());
      task.statefulGet().close();

      // One advance() takes only the first of the outputs queued by the resumed input.
      RowVector resume = makeInputRow(session, allocator, 2, 2000L);
      queue.put(resume);
      Assert.assertEquals(UpIterator.State.AVAILABLE, task.advance());
      task.statefulGet().close();

      task.close();
      resume.close();
    }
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

  private static RowVector makeInputRow(Session session, RootAllocator allocator, int id, long ts) {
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
