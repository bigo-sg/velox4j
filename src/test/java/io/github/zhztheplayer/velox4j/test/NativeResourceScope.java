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
package io.github.zhztheplayer.velox4j.test;

import java.util.concurrent.ConcurrentLinkedDeque;

import io.github.zhztheplayer.velox4j.jni.LocalSession;
import io.github.zhztheplayer.velox4j.jni.SessionHooks;

/**
 * Test-only scope that tracks sessions created while open and closes any that remain open when the
 * scope ends. Production {@link LocalSession#close()} always releases native resources itself.
 */
public final class NativeResourceScope implements AutoCloseable, SessionHooks.Tracker {
  private final ConcurrentLinkedDeque<LocalSession> sessions = new ConcurrentLinkedDeque<>();
  private SessionHooks.Tracker previous;
  private boolean closed;

  private NativeResourceScope() {}

  public static NativeResourceScope open() {
    NativeResourceScope scope = new NativeResourceScope();
    scope.previous = SessionHooks.install(scope);
    return scope;
  }

  @Override
  public void onCreated(LocalSession session) {
    sessions.addFirst(session);
  }

  @Override
  public void onClosed(LocalSession session) {
    sessions.remove(session);
  }

  @Override
  public synchronized void close() {
    if (closed) {
      return;
    }
    closed = true;
    SessionHooks.restore(previous);
    RuntimeException failure = null;
    for (LocalSession session : sessions) {
      try {
        session.close();
      } catch (RuntimeException e) {
        if (failure == null) {
          failure = e;
        } else {
          failure.addSuppressed(e);
        }
      }
    }
    sessions.clear();
    if (failure != null) {
      throw failure;
    }
  }
}
