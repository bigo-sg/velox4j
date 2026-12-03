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

#include "BlockingQueue.h"

namespace velox4j {
using namespace facebook::velox;

namespace {
void fulfillPromises(std::vector<ContinuePromise>& promises) {
  for (auto& promise : promises) {
    promise.setValue();
  }
  promises.clear();
}
} // namespace

std::string BlockingQueue::stateToString(State state) {
  switch (state) {
    case OPEN:
      return "OPEN";
    case FINISHED:
      return "FINISHED";
    case CLOSED:
      return "CLOSED";
  }
  VELOX_FAIL("unknown state");
}

BlockingQueue::BlockingQueue() = default;

BlockingQueue::~BlockingQueue() {
  close();
}

std::optional<RowVectorPtr> BlockingQueue::read(ContinueFuture& future) {
  std::unique_lock lock(mutex_);
  ensureNotClosed();
  if (!queue_.empty()) {
    auto rowVector = queue_.front();
    queue_.pop();
    return rowVector;
  }
  // Queue is empty, checks the current state. If it's FINISHED,
  // returns a nullptr to Velox to signal the stream is gracefully ended.
  if (state_ == FINISHED) {
    return nullptr;
  }

  // Register the waiter under the same lock used to check the queue, so a
  // concurrent put cannot arrive between the check and registration.
  // Replace any stale promise left by a timed-out wait/re-entry instead of
  // rejecting the new read (needed by StatefulSerialTask / gluten-flink).
  auto [readPromise, readFuture] =
      makeVeloxContinuePromiseContract("BlockingQueue::read");
  future = std::move(readFuture);
  promises_.clear();
  promises_.emplace_back(std::move(readPromise));
  return std::nullopt;
}

void BlockingQueue::put(RowVectorPtr rowVector) {
  std::vector<ContinuePromise> promises;
  {
    std::lock_guard lock(mutex_);
    ensureOpen();
    queue_.push(std::move(rowVector));
    promises.swap(promises_);
  }
  fulfillPromises(promises);
}

void BlockingQueue::noMoreInput() {
  std::vector<ContinuePromise> promises;
  {
    std::lock_guard lock(mutex_);
    ensureOpen();
    state_ = FINISHED;
    promises.swap(promises_);
  }
  fulfillPromises(promises);
}

bool BlockingQueue::empty() const {
  {
    std::lock_guard lock(mutex_);
    return queue_.empty();
  }
}

void BlockingQueue::ensureOpen() const {
  VELOX_CHECK(
      state_ == OPEN,
      "Queue is not open. Current state is {}",
      stateToString(state_));
}

void BlockingQueue::ensureNotClosed() const {
  VELOX_CHECK(state_ != CLOSED, "Queue was closed.");
}

void BlockingQueue::close() {
  std::vector<ContinuePromise> promises;
  {
    std::lock_guard lock(mutex_);
    if (state_ == CLOSED) {
      return;
    }
    state_ = CLOSED;
    promises.swap(promises_);
  }
  fulfillPromises(promises);
}
} // namespace velox4j
