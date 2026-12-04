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

import org.junit.runners.BlockJUnit4ClassRunner;
import org.junit.runners.model.FrameworkMethod;
import org.junit.runners.model.InitializationError;
import org.junit.runners.model.Statement;

/** Wraps each JUnit method, including its setup and teardown, in a native resource scope. */
public final class AutoCloseNativeResources extends BlockJUnit4ClassRunner {
  public AutoCloseNativeResources(Class<?> testClass) throws InitializationError {
    super(testClass);
  }

  @Override
  protected Statement methodBlock(FrameworkMethod method) {
    final Statement test = super.methodBlock(method);
    return new Statement() {
      @Override
      public void evaluate() throws Throwable {
        try (NativeResourceScope scope = NativeResourceScope.open()) {
          test.evaluate();
        }
      }
    };
  }
}
