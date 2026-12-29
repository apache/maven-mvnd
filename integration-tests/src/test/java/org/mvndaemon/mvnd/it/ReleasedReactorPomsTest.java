/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package org.mvndaemon.mvnd.it;

import javax.inject.Inject;

import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.mvndaemon.mvnd.assertj.TestClientOutput;
import org.mvndaemon.mvnd.client.Client;
import org.mvndaemon.mvnd.junit.MvndTest;
import org.mvndaemon.mvnd.junit.TestParameters;
import org.mvndaemon.mvnd.junit.TestRegistry;
import org.mvndaemon.mvnd.junit.TestUtils;

import static org.junit.jupiter.api.Assertions.assertEquals;

@MvndTest(projectDir = "src/test/projects/released-reactor-poms")
class ReleasedReactorPomsTest {

    @Inject
    Client client;

    @Inject
    TestParameters parameters;

    @Inject
    TestRegistry registry;

    @Test
    void changedParentAndBomAreReadAgain() throws InterruptedException {
        final Path projectDir = parameters.getTestDir().resolve("project");

        final TestClientOutput output1 = new TestClientOutput();
        client.execute(output1, "compile").assertFailure();
        output1.assertContainsMatchingSubsequence(
                "Building name-one 1", "The POM for .*:missing:jar:managed-one is missing");
        assertEquals(1, registry.getAll().size());
        final String daemonId = registry.getAll().get(0).getId();
        registry.awaitIdle(daemonId);

        TestUtils.replace(projectDir.resolve("pom.xml"), "name-one", "name-two");
        TestUtils.replace(projectDir.resolve("bom/pom.xml"), "managed-one", "managed-two");

        final TestClientOutput output2 = new TestClientOutput();
        client.execute(output2, "compile").assertFailure();
        output2.assertContainsMatchingSubsequence(
                "Building name-two 1", "The POM for .*:missing:jar:managed-two is missing");
        assertEquals(1, registry.getAll().size());
        assertEquals(daemonId, registry.getAll().get(0).getId());
    }
}
