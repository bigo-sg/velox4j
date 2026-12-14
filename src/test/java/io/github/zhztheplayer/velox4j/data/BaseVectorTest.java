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
package io.github.zhztheplayer.velox4j.data;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import com.fasterxml.jackson.databind.JsonNode;
import org.apache.arrow.memory.BufferAllocator;
import org.apache.arrow.memory.RootAllocator;
import org.apache.arrow.vector.TimeStampNanoTZVector;
import org.apache.arrow.vector.types.pojo.ArrowType;
import org.apache.arrow.vector.types.pojo.FieldType;
import org.junit.*;
import org.junit.runner.RunWith;

import io.github.zhztheplayer.velox4j.Velox4j;
import io.github.zhztheplayer.velox4j.memory.AllocationListener;
import io.github.zhztheplayer.velox4j.memory.MemoryManager;
import io.github.zhztheplayer.velox4j.serde.Serde;
import io.github.zhztheplayer.velox4j.session.Session;
import io.github.zhztheplayer.velox4j.test.AutoCloseNativeResources;
import io.github.zhztheplayer.velox4j.test.ResourceTests;
import io.github.zhztheplayer.velox4j.test.Velox4jTests;
import io.github.zhztheplayer.velox4j.type.IntegerType;
import io.github.zhztheplayer.velox4j.type.RealType;
import io.github.zhztheplayer.velox4j.type.RowType;
import io.github.zhztheplayer.velox4j.type.Type;

@RunWith(AutoCloseNativeResources.class)
public class BaseVectorTest {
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
  public void testCreateEmpty1() {
    final Type type = new RealType();
    final BaseVector vector = session.baseVectorOps().createEmpty(type);
    Assert.assertEquals(Serde.toPrettyJson(type), Serde.toPrettyJson(vector.getType()));
    Assert.assertEquals(0, vector.getSize());
  }

  @Test
  public void testCreateEmpty2() {
    final Type type =
        new RowType(List.of("foo2", "bar2"), List.of(new IntegerType(), new IntegerType()));
    final BaseVector vector = session.baseVectorOps().createEmpty(type);
    Assert.assertEquals(Serde.toPrettyJson(type), Serde.toPrettyJson(vector.getType()));
    Assert.assertEquals(0, vector.getSize());
  }

  @Test
  public void testToString() {
    final RowVector input = BaseVectorTests.newSampleRowVector(session);
    Assert.assertEquals(
        ResourceTests.readResourceAsString("vector-output/to-string-1.txt"), input.toString());
  }

  @Test
  public void testSlice() {
    final RowVector input = BaseVectorTests.newSampleRowVector(session);
    Assert.assertEquals(3, input.getSize());
    final RowVector sliced1 = input.slice(0, 2).asRowVector();
    final RowVector sliced2 = input.slice(2, 1).asRowVector();
    Assert.assertEquals(
        ResourceTests.readResourceAsString("vector-output/slice-1.txt"), sliced1.toString());
    Assert.assertEquals(
        ResourceTests.readResourceAsString("vector-output/slice-2.txt"), sliced2.toString());
  }

  @Test
  public void testAppend() {
    final RowVector input1 = BaseVectorTests.newSampleRowVector(session);
    final RowVector input2 = BaseVectorTests.newSampleRowVector(session);
    Assert.assertEquals(3, input1.getSize());
    Assert.assertEquals(3, input2.getSize());
    input1.append(input2);
    Assert.assertEquals(6, input1.getSize());
    Assert.assertEquals(3, input2.getSize());
    Assert.assertEquals(
        ResourceTests.readResourceAsString("vector-output/append-1.txt"), input1.toString());
    input2.append(input1);
    Assert.assertEquals(6, input1.getSize());
    Assert.assertEquals(9, input2.getSize());
    Assert.assertEquals(
        ResourceTests.readResourceAsString("vector-output/append-2.txt"), input2.toString());
  }

  @Test
  public void testSerializeTimestampNanosPrecision() {
    final BufferAllocator alloc = new RootAllocator(Long.MAX_VALUE);
    final TimeStampNanoTZVector arrowVector =
        new TimeStampNanoTZVector(
            "foo",
            FieldType.nullable(
                new ArrowType.Timestamp(org.apache.arrow.vector.types.TimeUnit.NANOSECOND, "UTC")),
            alloc);
    arrowVector.setValueCount(2);
    // Sub-millisecond nanoseconds: a millis-truncating serde would lose the
    // .456789 part of the fractional seconds.
    arrowVector.set(0, 123456789L);
    arrowVector.setNull(1);
    final BaseVector input = session.arrowOps().fromArrowVector(alloc, arrowVector);
    arrowVector.close();
    final BaseVector output =
        session.baseVectorOps().deserializeOne(BaseVectors.serializeOne(input));
    BaseVectorTests.assertEquals(input, output);
  }

  @Test
  public void testSerializeTypeHeaderCanonical() {
    final RowVector input = BaseVectorTests.newSampleRowVector(session);
    final byte[] first = BaseVectors.serializeOne(input);
    final byte[] second = BaseVectors.serializeOne(input);
    // The round-tripped vector holds a fresh type instance, so its header
    // must still equal the original's byte for byte.
    final BaseVector roundTripped = session.baseVectorOps().deserializeOne(first);
    final byte[] third = BaseVectors.serializeOne(roundTripped);
    Assert.assertArrayEquals(typeHeader(first), typeHeader(second));
    Assert.assertArrayEquals(typeHeader(first), typeHeader(third));
    // The header is the read-side cache key, so it must be canonical
    // (every object's keys in sorted order), not just self-consistent. The
    // check is structural rather than a literal, so a velox upgrade that
    // changes the type JSON layout does not break it.
    assertSortedKeys(Serde.parseTree(new String(typeHeader(first), StandardCharsets.UTF_8)));
  }

  private static void assertSortedKeys(JsonNode node) {
    if (node.isObject()) {
      final List<String> names = new ArrayList<>();
      node.fieldNames().forEachRemaining(names::add);
      final List<String> sorted = new ArrayList<>(names);
      Collections.sort(sorted);
      Assert.assertEquals(sorted, names);
      names.forEach(name -> assertSortedKeys(node.get(name)));
    } else if (node.isArray()) {
      node.forEach(BaseVectorTest::assertSortedKeys);
    }
  }

  // The frame's type JSON: magic (4), flags (1), then [int32 typeJsonLen],
  // then the JSON bytes.
  private static byte[] typeHeader(byte[] frame) {
    final int typeJsonLen = ByteBuffer.wrap(frame, 5, 4).order(ByteOrder.nativeOrder()).getInt();
    return Arrays.copyOfRange(frame, 9, 9 + typeJsonLen);
  }
}
