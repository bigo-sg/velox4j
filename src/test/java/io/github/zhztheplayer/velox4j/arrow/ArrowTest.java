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
package io.github.zhztheplayer.velox4j.arrow;

import org.apache.arrow.memory.BufferAllocator;
import org.apache.arrow.memory.RootAllocator;
import org.apache.arrow.vector.FieldVector;
import org.apache.arrow.vector.TimeStampVector;
import org.apache.arrow.vector.table.Table;
import org.apache.arrow.vector.types.TimeUnit;
import org.apache.arrow.vector.types.pojo.ArrowType;
import org.junit.*;
import org.junit.runner.RunWith;

import io.github.zhztheplayer.velox4j.Velox4j;
import io.github.zhztheplayer.velox4j.config.Config;
import io.github.zhztheplayer.velox4j.config.ConnectorConfig;
import io.github.zhztheplayer.velox4j.data.BaseVector;
import io.github.zhztheplayer.velox4j.data.BaseVectorTests;
import io.github.zhztheplayer.velox4j.data.RowVector;
import io.github.zhztheplayer.velox4j.data.SelectivityVector;
import io.github.zhztheplayer.velox4j.eval.Evaluation;
import io.github.zhztheplayer.velox4j.eval.Evaluator;
import io.github.zhztheplayer.velox4j.exception.VeloxException;
import io.github.zhztheplayer.velox4j.expression.ConstantTypedExpr;
import io.github.zhztheplayer.velox4j.expression.TypedExpr;
import io.github.zhztheplayer.velox4j.memory.AllocationListener;
import io.github.zhztheplayer.velox4j.memory.MemoryManager;
import io.github.zhztheplayer.velox4j.session.Session;
import io.github.zhztheplayer.velox4j.test.AutoCloseNativeResources;
import io.github.zhztheplayer.velox4j.test.Velox4jTests;
import io.github.zhztheplayer.velox4j.type.TimestampType;
import io.github.zhztheplayer.velox4j.variant.TimestampValue;

@RunWith(AutoCloseNativeResources.class)
public class ArrowTest {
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
  public void testBaseVectorRoundTrip() {
    final RowVector input = BaseVectorTests.newSampleRowVector(session);
    final BufferAllocator alloc = new RootAllocator(Long.MAX_VALUE);
    final FieldVector arrowVector = Arrow.toArrowVector(alloc, input);
    final BaseVector imported = session.arrowOps().fromArrowVector(alloc, arrowVector);
    BaseVectorTests.assertEquals(input, imported);
    arrowVector.close();
  }

  @Test
  public void testRowVectorRoundTrip() {
    final RowVector input = BaseVectorTests.newSampleRowVector(session);
    final BufferAllocator alloc = new RootAllocator(Long.MAX_VALUE);
    final Table arrowTable = Arrow.toArrowTable(alloc, input);
    final RowVector imported = session.arrowOps().fromArrowTable(alloc, arrowTable);
    BaseVectorTests.assertEquals(input, imported);
    arrowTable.close();
  }

  // Exports a vector of one timestamp through the C Data Interface.
  private FieldVector exportTimestamp(long seconds, long nanos) {
    final RowVector input = BaseVectorTests.newSampleRowVector(session);
    final int size = input.getSize();
    final SelectivityVector sv = session.selectivityVectorOps().create(size);
    final TypedExpr constant =
        new ConstantTypedExpr(new TimestampType(), TimestampValue.create(seconds, nanos), null);
    final Evaluator evaluator =
        session
            .evaluationOps()
            .createEvaluator(new Evaluation(constant, Config.empty(), ConnectorConfig.empty()));
    final BaseVector result = evaluator.eval(sv, input);
    final BufferAllocator alloc = new RootAllocator(Long.MAX_VALUE);
    return Arrow.toArrowVector(alloc, result);
  }

  private static TimeUnit unitOf(FieldVector vector) {
    return ((ArrowType.Timestamp) vector.getField().getType()).getUnit();
  }

  // A vector is exported in the finest int64 unit its whole value fits in:
  // the nanosecond bounds are decided by the seconds and the nanos together,
  // and a value beyond the microseconds falls back to milliseconds.
  @Test
  public void testTimestampExportUnit() {
    FieldVector vector = exportTimestamp(9_223_372_036L, 854_775_807L);
    Assert.assertEquals(TimeUnit.NANOSECOND, unitOf(vector));
    Assert.assertEquals(Long.MAX_VALUE, ((TimeStampVector) vector).get(0));
    vector.close();

    vector = exportTimestamp(-9_223_372_036L, 0L);
    Assert.assertEquals(TimeUnit.NANOSECOND, unitOf(vector));
    Assert.assertEquals(-9_223_372_036_000_000_000L, ((TimeStampVector) vector).get(0));
    vector.close();

    vector = exportTimestamp(9_223_372_036L, 900_000_000L);
    Assert.assertEquals(TimeUnit.MICROSECOND, unitOf(vector));
    Assert.assertEquals(9_223_372_036_900_000L, ((TimeStampVector) vector).get(0));
    vector.close();

    vector = exportTimestamp(9_223_372_036_854L, 775_807_999L);
    Assert.assertEquals(TimeUnit.MICROSECOND, unitOf(vector));
    Assert.assertEquals(Long.MAX_VALUE, ((TimeStampVector) vector).get(0));
    vector.close();

    vector = exportTimestamp(9_223_372_036_854L, 775_808_000L);
    Assert.assertEquals(TimeUnit.MILLISECOND, unitOf(vector));
    Assert.assertEquals(9_223_372_036_854_775L, ((TimeStampVector) vector).get(0));
    vector.close();
  }

  // Flink's timestamp range ends at the int64 milliseconds: beyond them there
  // is no int64 Arrow unit left, and the export fails instead of overflowing.
  @Test
  public void testTimestampExportBeyondMillisecondsFails() {
    Assert.assertThrows(VeloxException.class, () -> exportTimestamp(9_223_372_036_854_776L, 0L));
  }
}
