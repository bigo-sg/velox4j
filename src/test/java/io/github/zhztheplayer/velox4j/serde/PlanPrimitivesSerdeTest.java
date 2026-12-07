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

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.Assert;
import org.junit.BeforeClass;
import org.junit.Test;

import io.github.zhztheplayer.velox4j.Velox4j;
import io.github.zhztheplayer.velox4j.expression.ConstantTypedExpr;
import io.github.zhztheplayer.velox4j.plan.HashPartitionFunctionSpec;
import io.github.zhztheplayer.velox4j.plan.LocalPartitionNode;
import io.github.zhztheplayer.velox4j.plan.PartitionFunctionSpec;
import io.github.zhztheplayer.velox4j.plan.PlanNode;
import io.github.zhztheplayer.velox4j.serializable.ISerializable;
import io.github.zhztheplayer.velox4j.stateful.KeyedStateSpec;
import io.github.zhztheplayer.velox4j.test.Velox4jTests;
import io.github.zhztheplayer.velox4j.type.BigIntType;
import io.github.zhztheplayer.velox4j.type.IntegerType;
import io.github.zhztheplayer.velox4j.type.RowType;
import io.github.zhztheplayer.velox4j.type.Type;
import io.github.zhztheplayer.velox4j.variant.BigIntValue;
import io.github.zhztheplayer.velox4j.variant.IntegerValue;

/**
 * Java-side JSON serde of the plan primitives every keyed operator shares: the keyed-state spec,
 * the partition function spec base (which has to come back as the concrete spec it was written
 * from) and the hash partition spec's constants. Every case is a plain round trip through {@link
 * Serde} on the Java side: no session is opened and no native serde call is made. Only the one-time
 * registry initialization goes through {@link Velox4j#initialize()}, like every other test of this
 * JVM, because the registry registration is not idempotent.
 */
public class PlanPrimitivesSerdeTest {

  @BeforeClass
  public static void initialize() {
    Velox4jTests.ensureInitialized();
  }

  // Writes 'in' as JSON, reads it back as 'type' and checks that writing the result gives the
  // same JSON. Returns the deserialized object for field assertions.
  private static <T extends ISerializable> T roundTrip(T in, Class<? extends T> type) {
    final String json = Serde.toPrettyJson(in);
    final T out = Serde.fromJson(json, type);
    Assert.assertEquals(Serde.parseTree(json), Serde.parseTree(Serde.toPrettyJson(out)));
    return out;
  }

  // Type has neither equals nor toString, so types are compared as JSON.
  private static String json(ISerializable value) {
    return Serde.toPrettyJson(value);
  }

  private static ConstantTypedExpr intConstant(int value) {
    return new ConstantTypedExpr(new IntegerType(), new IntegerValue(value), null);
  }

  @Test
  public void testKeyedStateSpecRoundTrip() {
    final List<Type> keyTypes = List.of(new IntegerType(), new BigIntType());
    final KeyedStateSpec spec = new KeyedStateSpec(List.of(0, 2), keyTypes);
    final KeyedStateSpec out = roundTrip(spec, KeyedStateSpec.class);
    Assert.assertEquals(List.of(0, 2), out.getKeyChannels());
    // Type has neither equals nor toString: compare the JSON of each type.
    Assert.assertEquals(keyTypes.size(), out.getKeyTypes().size());
    for (int i = 0; i < keyTypes.size(); i++) {
      Assert.assertEquals(json(keyTypes.get(i)), json(out.getKeyTypes().get(i)));
    }
  }

  // The spec is a registered ISerializable: JSON that names the type resolves to the concrete
  // class even when the caller only names the base type.
  @Test
  public void testKeyedStateSpecResolvesThroughTheRegistry() {
    final KeyedStateSpec spec = new KeyedStateSpec(List.of(1), List.of(new BigIntType()));
    final String json = Serde.toPrettyJson(spec);
    Assert.assertEquals("KeyedStateSpec", Serde.parseTree(json).get("name").asText());
    final ISerializable out = Serde.fromJson(json, ISerializable.class);
    Assert.assertTrue(out instanceof KeyedStateSpec);
    Assert.assertEquals(Serde.parseTree(json), Serde.parseTree(Serde.toPrettyJson(out)));
  }

  // LocalPartitionNode declares its partition function spec as the base type. The round trip has
  // to hand back the concrete hash spec with all of its fields, constants included.
  @Test
  public void testBaseTypedPartitionSpecRestoresTheConcreteHashSpec() {
    final RowType inputType = SerdeTests.newSampleOutputType();
    final PlanNode scan = SerdeTests.newSampleTableScanNode("id-1", inputType);
    final HashPartitionFunctionSpec spec =
        new HashPartitionFunctionSpec(inputType, List.of(1), List.of(intConstant(7)));
    final LocalPartitionNode node =
        new LocalPartitionNode("id-2", List.of(scan), "HASH", false, spec);

    final String json = Serde.toPrettyJson(node);
    final JsonNode specJson = Serde.parseTree(json).get("partitionFunctionSpec");
    Assert.assertEquals("HashPartitionFunctionSpec", specJson.get("name").asText());
    Assert.assertEquals(1, specJson.get("constants").size());

    final LocalPartitionNode out = roundTrip(node, LocalPartitionNode.class);
    Assert.assertTrue(out.getPartitionFunctionSpec() instanceof HashPartitionFunctionSpec);
    final HashPartitionFunctionSpec hash =
        (HashPartitionFunctionSpec) out.getPartitionFunctionSpec();
    Assert.assertEquals(json(inputType), json(hash.getInputType()));
    Assert.assertEquals(List.of(1), hash.getKeyChannels());
    Assert.assertEquals(1, hash.getConstants().size());
    Assert.assertEquals(json(new IntegerType()), json(hash.getConstants().get(0).getReturnType()));
    Assert.assertEquals(new IntegerValue(7), hash.getConstants().get(0).getValue());
  }

  @Test
  public void testHashPartitionSpecKeepsItsConstants() {
    final RowType inputType = SerdeTests.newSampleOutputType();
    final HashPartitionFunctionSpec spec =
        new HashPartitionFunctionSpec(
            inputType,
            List.of(0, 1),
            List.of(
                intConstant(5),
                new ConstantTypedExpr(new BigIntType(), new BigIntValue(9L), null)));
    final PartitionFunctionSpec out = roundTrip(spec, PartitionFunctionSpec.class);
    Assert.assertTrue(out instanceof HashPartitionFunctionSpec);
    final HashPartitionFunctionSpec hash = (HashPartitionFunctionSpec) out;
    Assert.assertEquals(json(inputType), json(hash.getInputType()));
    Assert.assertEquals(List.of(0, 1), hash.getKeyChannels());
    Assert.assertEquals(2, hash.getConstants().size());
    Assert.assertEquals(new IntegerValue(5), hash.getConstants().get(0).getValue());
    Assert.assertEquals(new BigIntValue(9L), hash.getConstants().get(1).getValue());
    Assert.assertEquals(json(new BigIntType()), json(hash.getConstants().get(1).getReturnType()));
  }

  // The two-argument constructor predates the constants: it declares none, writes an empty list
  // and reads back as a spec without constants.
  // A JSON without "constants" - the C++ spec always writes the field, but a reader must not
  // depend on it - comes back with an empty list instead of null, and the field is written again
  // as an empty list, both when the spec is the root value and when it sits in a base-typed field.
  @Test
  public void testMissingConstantsDeserializeToAnEmptyList() {
    final HashPartitionFunctionSpec spec =
        new HashPartitionFunctionSpec(SerdeTests.newSampleOutputType(), List.of(0));
    final ObjectNode original = (ObjectNode) Serde.parseTree(Serde.toPrettyJson(spec));
    Assert.assertTrue(original.has("constants"));
    final ObjectNode withoutConstants = original.deepCopy();
    withoutConstants.remove("constants");

    final HashPartitionFunctionSpec direct =
        Serde.fromJson(withoutConstants.toString(), HashPartitionFunctionSpec.class);
    assertEmptyConstants(direct, original);

    final PlanNode scan =
        SerdeTests.newSampleTableScanNode("id-1", SerdeTests.newSampleOutputType());
    final LocalPartitionNode node =
        new LocalPartitionNode("id-2", List.of(scan), "HASH", false, spec);
    final ObjectNode nodeOriginal = (ObjectNode) Serde.parseTree(Serde.toPrettyJson(node));
    Assert.assertTrue(nodeOriginal.get("partitionFunctionSpec").has("constants"));
    final ObjectNode nodeWithoutConstants = nodeOriginal.deepCopy();
    ((ObjectNode) nodeWithoutConstants.get("partitionFunctionSpec")).remove("constants");

    final LocalPartitionNode restored =
        Serde.fromJson(nodeWithoutConstants.toString(), LocalPartitionNode.class);
    Assert.assertTrue(restored.getPartitionFunctionSpec() instanceof HashPartitionFunctionSpec);
    final HashPartitionFunctionSpec nested =
        (HashPartitionFunctionSpec) restored.getPartitionFunctionSpec();
    Assert.assertEquals(List.of(0), nested.getKeyChannels());
    assertEmptyConstants(nested, (ObjectNode) nodeOriginal.get("partitionFunctionSpec"));
  }

  // The deserialized spec has an empty, non-null constant list, and serializing it again writes
  // the field as an empty list - the same JSON the two-argument constructor produces.
  private static void assertEmptyConstants(HashPartitionFunctionSpec spec, JsonNode expectedJson) {
    Assert.assertNotNull(spec.getConstants());
    Assert.assertTrue(spec.getConstants().isEmpty());
    Assert.assertEquals(expectedJson, Serde.parseTree(Serde.toPrettyJson(spec)));
  }

  @Test
  public void testTwoArgHashPartitionSpecHasNoConstants() {
    final HashPartitionFunctionSpec spec =
        new HashPartitionFunctionSpec(SerdeTests.newSampleOutputType(), List.of(0));
    Assert.assertTrue(spec.getConstants().isEmpty());
    final JsonNode json = Serde.parseTree(Serde.toPrettyJson(spec));
    Assert.assertTrue(json.get("constants").isArray());
    Assert.assertEquals(0, json.get("constants").size());
    Assert.assertTrue(roundTrip(spec, HashPartitionFunctionSpec.class).getConstants().isEmpty());
  }
}
