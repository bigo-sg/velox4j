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

import java.util.Collections;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonGetter;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;

public class PulsarConnectorSplit extends ConnectorSplit {
  private final String serviceUrl;
  private final String topic;
  private final String subscriptionName;
  private final String format;
  private final List<TopicPartitionOffset> topicPartitions;
  private int partitionIndex;
  private String startMessageId;
  private String endMessageId;
  private boolean startMessageIdInclusive;

  @JsonCreator
  public PulsarConnectorSplit(
      @JsonProperty("connectorId") String connectorId,
      @JsonProperty("serviceUrl") String serviceUrl,
      @JsonProperty("topic") String topic,
      @JsonProperty("subscriptionName") String subscriptionName,
      @JsonProperty("format") String format,
      @JsonProperty("topicPartitions") List<TopicPartitionOffset> topicPartitions) {
    super(connectorId, 0, false);
    this.serviceUrl = serviceUrl;
    this.topic = topic;
    this.subscriptionName = subscriptionName;
    this.format = format;
    this.topicPartitions =
        topicPartitions == null ? Collections.emptyList() : List.copyOf(topicPartitions);
    this.partitionIndex = -1;
    this.startMessageId = "";
    this.endMessageId = "";
    this.startMessageIdInclusive = true;
  }

  /** Kept for callers using the previous single-partition API. */
  public PulsarConnectorSplit(
      String connectorId,
      String serviceUrl,
      String topic,
      String subscriptionName,
      String format,
      Integer partitionIndex,
      String startMessageId,
      String endMessageId,
      Boolean startMessageIdInclusive) {
    this(
        connectorId,
        serviceUrl,
        topic,
        subscriptionName,
        format,
        partitionIndex == null || partitionIndex < 0
            ? Collections.emptyList()
            : List.of(
                new TopicPartitionOffset(
                    topic + "-partition-" + partitionIndex,
                    startMessageId,
                    startMessageIdInclusive == null || startMessageIdInclusive)));
    this.partitionIndex = partitionIndex == null ? -1 : partitionIndex;
    this.startMessageId = startMessageId == null ? "" : startMessageId;
    this.endMessageId = endMessageId == null ? "" : endMessageId;
    this.startMessageIdInclusive = startMessageIdInclusive == null || startMessageIdInclusive;
  }

  public PulsarConnectorSplit(
      String connectorId, String serviceUrl, String topic, String subscriptionName, String format) {
    this(connectorId, serviceUrl, topic, subscriptionName, format, Collections.emptyList());
  }

  @JsonGetter("serviceUrl")
  public String getServiceUrl() {
    return serviceUrl;
  }

  @JsonGetter("topic")
  public String getTopic() {
    return topic;
  }

  @JsonGetter("subscriptionName")
  public String getSubscriptionName() {
    return subscriptionName;
  }

  @JsonGetter("format")
  public String getFormat() {
    return format;
  }

  @JsonGetter("topicPartitions")
  public List<TopicPartitionOffset> getTopicPartitions() {
    return topicPartitions;
  }

  @JsonIgnore
  public int getPartitionIndex() {
    return partitionIndex;
  }

  @JsonIgnore
  public String getStartMessageId() {
    return startMessageId;
  }

  @JsonIgnore
  public String getEndMessageId() {
    return endMessageId;
  }

  @JsonIgnore
  public boolean isStartMessageIdInclusive() {
    return startMessageIdInclusive;
  }

  @Override
  @JsonIgnore
  public long getSplitWeight() {
    return super.getSplitWeight();
  }

  @Override
  @JsonIgnore
  public boolean isCacheable() {
    return super.isCacheable();
  }

  public static final class TopicPartitionOffset {
    private final String partitionedTopic;
    private final String messageId;
    private final boolean startMessageIdInclusive;

    @JsonCreator
    public TopicPartitionOffset(
        @JsonProperty("partitionedTopic") String partitionedTopic,
        @JsonProperty("messageId") String messageId,
        @JsonProperty("startMessageIdInclusive") boolean startMessageIdInclusive) {
      this.partitionedTopic = partitionedTopic;
      this.messageId = messageId == null ? "" : messageId;
      this.startMessageIdInclusive = startMessageIdInclusive;
    }

    @JsonGetter("partitionedTopic")
    public String getPartitionedTopic() {
      return partitionedTopic;
    }

    @JsonGetter("messageId")
    public String getMessageId() {
      return messageId;
    }

    @JsonGetter("startMessageIdInclusive")
    public boolean isStartMessageIdInclusive() {
      return startMessageIdInclusive;
    }
  }
}
