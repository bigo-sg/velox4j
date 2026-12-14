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
package io.github.zhztheplayer.velox4j.jni;

/**
 * Optional session lifecycle hooks. Production close never depends on a tracker being installed;
 * tests may install a tracker to auto-close sessions created inside a scope.
 */
public final class SessionHooks {
  public interface Tracker {
    void onCreated(LocalSession session);

    void onClosed(LocalSession session);
  }

  private static final InheritableThreadLocal<Tracker> CURRENT = new InheritableThreadLocal<>();

  private SessionHooks() {}

  /** Installs {@code tracker} for the current thread and returns the previous tracker. */
  public static Tracker install(Tracker tracker) {
    Tracker previous = CURRENT.get();
    CURRENT.set(tracker);
    return previous;
  }

  /** Restores a tracker previously returned by {@link #install(Tracker)}. */
  public static void restore(Tracker previous) {
    if (previous == null) {
      CURRENT.remove();
    } else {
      CURRENT.set(previous);
    }
  }

  static void notifyCreated(LocalSession session) {
    Tracker tracker = CURRENT.get();
    if (tracker != null) {
      tracker.onCreated(session);
    }
  }

  static void notifyClosed(LocalSession session) {
    Tracker tracker = CURRENT.get();
    if (tracker != null) {
      tracker.onClosed(session);
    }
  }
}
