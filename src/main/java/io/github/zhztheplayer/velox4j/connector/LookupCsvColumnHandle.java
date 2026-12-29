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
package io.github.zhztheplayer.velox4j.connector;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonGetter;
import com.fasterxml.jackson.annotation.JsonProperty;

import io.github.zhztheplayer.velox4j.type.Type;

/** Column handle of the CSV lookup table: the table column name and type. */
public final class LookupCsvColumnHandle extends ColumnHandle {
  private final String columnName;
  private final Type columnType;

  @JsonCreator
  public LookupCsvColumnHandle(
      @JsonProperty("columnName") String columnName, @JsonProperty("columnType") Type columnType) {
    this.columnName = columnName;
    this.columnType = columnType;
  }

  @JsonGetter("columnName")
  public String getColumnName() {
    return columnName;
  }

  @JsonGetter("columnType")
  public Type getColumnType() {
    return columnType;
  }
}
