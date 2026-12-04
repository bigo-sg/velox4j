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
package io.github.zhztheplayer.velox4j.functions;

import java.nio.charset.StandardCharsets;
import java.util.List;

import org.apache.arrow.memory.BufferAllocator;
import org.apache.arrow.memory.RootAllocator;
import org.apache.arrow.vector.FieldVector;
import org.apache.arrow.vector.VarCharVector;
import org.apache.arrow.vector.VectorSchemaRoot;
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
import io.github.zhztheplayer.velox4j.data.BaseVector;
import io.github.zhztheplayer.velox4j.data.RowVector;
import io.github.zhztheplayer.velox4j.data.SelectivityVector;
import io.github.zhztheplayer.velox4j.eval.Evaluation;
import io.github.zhztheplayer.velox4j.eval.Evaluator;
import io.github.zhztheplayer.velox4j.expression.CallTypedExpr;
import io.github.zhztheplayer.velox4j.expression.ConstantTypedExpr;
import io.github.zhztheplayer.velox4j.expression.FieldAccessTypedExpr;
import io.github.zhztheplayer.velox4j.expression.TypedExpr;
import io.github.zhztheplayer.velox4j.memory.AllocationListener;
import io.github.zhztheplayer.velox4j.memory.MemoryManager;
import io.github.zhztheplayer.velox4j.session.Session;
import io.github.zhztheplayer.velox4j.test.AutoCloseNativeResources;
import io.github.zhztheplayer.velox4j.test.Velox4jTests;
import io.github.zhztheplayer.velox4j.type.IntegerType;
import io.github.zhztheplayer.velox4j.type.VarCharType;
import io.github.zhztheplayer.velox4j.variant.IntegerValue;
import io.github.zhztheplayer.velox4j.variant.VarCharValue;
import io.github.zhztheplayer.velox4j.variant.Variant;

@RunWith(AutoCloseNativeResources.class)
public class JsonValueFlinkTest {
  private static final int ON_NULL = 0;
  private static final int ON_ERROR = 1;
  private static final int ON_DEFAULT = 2;

  private static MemoryManager memoryManager;
  private Session session;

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
  }

  @After
  public void tearDown() throws Exception {
    session.close();
  }

  private RowVector makeVarcharRowVector(String... values) {
    BufferAllocator alloc = new RootAllocator();
    VarCharVector vec = new VarCharVector("c0", alloc);
    vec.allocateNew();
    for (int i = 0; i < values.length; i++) {
      if (values[i] != null) {
        vec.set(i, values[i].getBytes(StandardCharsets.UTF_8));
      } else {
        vec.setNull(i);
      }
    }
    vec.setValueCount(values.length);
    VectorSchemaRoot root = VectorSchemaRoot.of(vec);
    return session.arrowOps().fromArrowTable(alloc, new org.apache.arrow.vector.table.Table(root));
  }

  private TypedExpr stringConst(String value) {
    return new ConstantTypedExpr(new VarCharType(), new VarCharValue(value), null);
  }

  private TypedExpr intConst(int value) {
    return new ConstantTypedExpr(new IntegerType(), new IntegerValue(value), null);
  }

  private TypedExpr jsonValue(
      TypedExpr json,
      String path,
      int onEmpty,
      Variant onEmptyDefault,
      int onError,
      Variant onErrorDefault) {
    return new CallTypedExpr(
        new VarCharType(),
        List.of(
            json,
            stringConst(path),
            intConst(onEmpty),
            new ConstantTypedExpr(new VarCharType(), onEmptyDefault, null),
            intConst(onError),
            new ConstantTypedExpr(new VarCharType(), onErrorDefault, null)),
        "json_value");
  }

  private BaseVector eval(TypedExpr expr, RowVector input) {
    Evaluation eval = new Evaluation(expr, Config.empty(), ConnectorConfig.empty());
    try (SelectivityVector sv = session.selectivityVectorOps().create(input.getSize());
        Evaluator evaluator = session.evaluationOps().createEvaluator(eval)) {
      return evaluator.eval(sv, input);
    }
  }

  @Test
  public void testScalarExtraction() {
    try (RowVector input = makeVarcharRowVector("{\"a\":42}", "{\"a\":\"x\"}", "{\"b\":1}")) {
      BaseVector result =
          eval(
              jsonValue(
                  FieldAccessTypedExpr.create(new VarCharType(), "c0"),
                  "$.a",
                  ON_NULL,
                  new VarCharValue(null),
                  ON_NULL,
                  new VarCharValue(null)),
              input);
      try (BufferAllocator alloc = new RootAllocator();
          FieldVector fv = Arrow.toArrowVector(alloc, result)) {
        Assert.assertEquals(3, fv.getValueCount());
        VarCharVector vc = (VarCharVector) fv;
        Assert.assertEquals("42", new String(vc.get(0), StandardCharsets.UTF_8));
        Assert.assertEquals("x", new String(vc.get(1), StandardCharsets.UTF_8));
        Assert.assertTrue("missing path should yield null", fv.isNull(2));
      }
    }
  }

  @Test
  public void testTypedNullDefaultOnError() {
    // DEFAULT NULL must carry a typed null (VarCharValue(null)), not the text "null".
    try (RowVector input = makeVarcharRowVector("{}")) {
      BaseVector result =
          eval(
              jsonValue(
                  FieldAccessTypedExpr.create(new VarCharType(), "c0"),
                  "strict $.missing",
                  ON_NULL,
                  new VarCharValue(null),
                  ON_DEFAULT,
                  new VarCharValue(null)),
              input);
      try (BufferAllocator alloc = new RootAllocator();
          FieldVector fv = Arrow.toArrowVector(alloc, result)) {
        Assert.assertEquals(1, fv.getValueCount());
        Assert.assertTrue("DEFAULT NULL should yield SQL NULL", fv.isNull(0));
      }
    }
  }

  @Test
  public void testMalformedLaxVsStrict() {
    try (RowVector input = makeVarcharRowVector("not-json")) {
      // lax: malformed JSON follows the mode -> ON EMPTY default.
      BaseVector laxResult =
          eval(
              jsonValue(
                  FieldAccessTypedExpr.create(new VarCharType(), "c0"),
                  "lax $.a",
                  ON_DEFAULT,
                  new VarCharValue("empty"),
                  ON_DEFAULT,
                  new VarCharValue("error")),
              input);
      try (BufferAllocator alloc = new RootAllocator();
          FieldVector fv = Arrow.toArrowVector(alloc, laxResult)) {
        Assert.assertEquals(1, fv.getValueCount());
        VarCharVector vc = (VarCharVector) fv;
        Assert.assertEquals("empty", new String(vc.get(0), StandardCharsets.UTF_8));
      }

      // strict: malformed JSON -> ON ERROR default.
      BaseVector strictResult =
          eval(
              jsonValue(
                  FieldAccessTypedExpr.create(new VarCharType(), "c0"),
                  "strict $.a",
                  ON_DEFAULT,
                  new VarCharValue("empty"),
                  ON_DEFAULT,
                  new VarCharValue("error")),
              input);
      try (BufferAllocator alloc = new RootAllocator();
          FieldVector fv = Arrow.toArrowVector(alloc, strictResult)) {
        Assert.assertEquals(1, fv.getValueCount());
        VarCharVector vc = (VarCharVector) fv;
        Assert.assertEquals("error", new String(vc.get(0), StandardCharsets.UTF_8));
      }
    }
  }
}
