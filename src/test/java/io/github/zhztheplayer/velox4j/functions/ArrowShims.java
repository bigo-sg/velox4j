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

import org.apache.arrow.memory.BufferAllocator;
import org.apache.arrow.memory.RootAllocator;
import org.apache.arrow.vector.FieldVector;
import org.apache.arrow.vector.TimeStampVector;
import org.apache.arrow.vector.VarCharVector;
import org.apache.arrow.vector.VectorSchemaRoot;
import org.apache.arrow.vector.types.TimeUnit;
import org.apache.arrow.vector.types.pojo.ArrowType;

import io.github.zhztheplayer.velox4j.arrow.Arrow;
import io.github.zhztheplayer.velox4j.data.BaseVector;
import io.github.zhztheplayer.velox4j.data.RowVector;
import io.github.zhztheplayer.velox4j.session.Session;

/** Test helpers shared by the Flink-preset function tests. */
final class ArrowShims {

  private ArrowShims() {}

  /** A one-row row vector with a single null column, for constant-only evaluations. */
  static RowVector oneNullRow(Session session) {
    // The allocator intentionally stays open: the imported RowVector keeps
    // referencing its memory (same pattern as RegexpExtractFlinkTest).
    BufferAllocator alloc = new RootAllocator();
    VarCharVector vec = new VarCharVector("c0", alloc);
    vec.allocateNew();
    vec.setNull(0);
    vec.setValueCount(1);
    VectorSchemaRoot root = VectorSchemaRoot.of(vec);
    return session.arrowOps().fromArrowTable(alloc, new org.apache.arrow.vector.table.Table(root));
  }

  /** Reads a one-row TIMESTAMP result as {seconds, nanos}. */
  static long[] readTimestamp(BaseVector result) {
    try (BufferAllocator alloc = new RootAllocator();
        FieldVector fv = Arrow.toArrowVector(alloc, result)) {
      long nanos = readNanos(fv, 0);
      return new long[] {
        Math.floorDiv(nanos, 1_000_000_000L), Math.floorMod(nanos, 1_000_000_000L)
      };
    }
  }

  /** Reads one TIMESTAMP value as nanoseconds since epoch; the export unit varies with the data. */
  static long readNanos(FieldVector fv, int index) {
    TimeUnit unit = ((ArrowType.Timestamp) fv.getField().getType()).getUnit();
    long value = ((TimeStampVector) fv).get(index);
    if (unit == TimeUnit.MICROSECOND) {
      return value * 1_000L;
    }
    assert unit == TimeUnit.NANOSECOND : unit;
    return value;
  }
}
