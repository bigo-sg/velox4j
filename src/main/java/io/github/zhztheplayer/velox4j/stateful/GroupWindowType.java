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

import com.fasterxml.jackson.annotation.JsonValue;

/**
 * Java binding of the velox {@code WindowType} enum for group windows ({@code
 * experimental/stateful/window/Window.h}), named distinctly from the over-window frame type {@code
 * window.WindowType}. The int value is the wire form: the plan node carries it as an integer and
 * the native side reads it with {@code obj["windowType"].asInt()}.
 */
public enum GroupWindowType {
  HOP(0),
  TUMBLE(1),
  SESSION(2),
  CUMULATIVE(3);

  private final int value;

  GroupWindowType(int value) {
    this.value = value;
  }

  @JsonValue
  public int toValue() {
    return value;
  }
}
