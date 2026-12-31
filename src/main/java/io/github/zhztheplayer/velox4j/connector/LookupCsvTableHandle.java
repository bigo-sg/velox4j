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

import io.github.zhztheplayer.velox4j.type.RowType;

/**
 * Table handle of the CSV lookup table: the file to read, the table schema (column names and types
 * in file order), the key column the lookup joins on, and whether the file starts with a header
 * line.
 */
public final class LookupCsvTableHandle extends ConnectorTableHandle {
  private final String filePath;
  private final RowType tableType;
  private final String keyColumn;
  private final boolean hasHeader;

  @JsonCreator
  public LookupCsvTableHandle(
      @JsonProperty("connectorId") String connectorId,
      @JsonProperty("filePath") String filePath,
      @JsonProperty("tableType") RowType tableType,
      @JsonProperty("keyColumn") String keyColumn,
      @JsonProperty("hasHeader") boolean hasHeader) {
    super(connectorId);
    this.filePath = filePath;
    this.tableType = tableType;
    this.keyColumn = keyColumn;
    this.hasHeader = hasHeader;
  }

  @JsonGetter("filePath")
  public String getFilePath() {
    return filePath;
  }

  @JsonGetter("tableType")
  public RowType getTableType() {
    return tableType;
  }

  @JsonGetter("keyColumn")
  public String getKeyColumn() {
    return keyColumn;
  }

  @JsonGetter("hasHeader")
  public boolean isHasHeader() {
    return hasHeader;
  }
}
