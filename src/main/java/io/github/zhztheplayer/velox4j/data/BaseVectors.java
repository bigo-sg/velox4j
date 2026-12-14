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

import java.util.List;

import com.google.common.base.Preconditions;

import io.github.zhztheplayer.velox4j.jni.JniApi;
import io.github.zhztheplayer.velox4j.jni.StaticJniApi;
import io.github.zhztheplayer.velox4j.type.Type;

public class BaseVectors {
  private final JniApi jniApi;

  public BaseVectors(JniApi jniApi) {
    this.jniApi = jniApi;
  }

  public BaseVector createEmpty(Type type) {
    return jniApi.createEmptyBaseVector(type);
  }

  public static byte[] serializeOne(BaseVector vector) {
    return StaticJniApi.get().baseVectorSerialize(List.of(vector));
  }

  public BaseVector deserializeOne(byte[] serialized) {
    final List<BaseVector> vectors = jniApi.baseVectorDeserialize(serialized);
    Preconditions.checkState(
        vectors.size() == 1, "Expected one vector, but got %s", vectors.size());
    return vectors.get(0);
  }

  public static byte[] serializeAll(List<? extends BaseVector> vectors) {
    return StaticJniApi.get().baseVectorSerialize(vectors);
  }

  // The legacy (VectorSaver) encoding, only for vector payloads embedded in
  // plan JSON: velox core's own create() methods read those fields and
  // expect this format.
  public static byte[] serializeLegacyOne(BaseVector vector) {
    return StaticJniApi.get().baseVectorSerializeLegacy(List.of(vector));
  }

  public static byte[] serializeLegacyAll(List<? extends BaseVector> vectors) {
    return StaticJniApi.get().baseVectorSerializeLegacy(vectors);
  }

  public List<BaseVector> deserializeAll(byte[] serialized) {
    return jniApi.baseVectorDeserialize(serialized);
  }
}
