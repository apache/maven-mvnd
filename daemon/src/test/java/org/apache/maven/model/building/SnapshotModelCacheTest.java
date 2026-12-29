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
package org.apache.maven.model.building;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import org.apache.maven.model.DependencyManagement;
import org.apache.maven.model.Model;
import org.eclipse.aether.repository.LocalRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

class SnapshotModelCacheTest {

    @TempDir
    Path tempDir;

    private final ModelCache globalCache = new MapModelCache();
    private final LocalRepository localRepository = new LocalRepository(new File("target/repo"));

    @Test
    void releasedParentFromLocalRepositoryIsKept() {
        ModelData parent = model("target/repo/g/a/1/a-1.pom");
        newBuild().put("g", "a", "1", "raw", parent);
        assertSame(parent, newBuild().get("g", "a", "1", "raw"));
    }

    @Test
    void snapshotParentFromLocalRepositoryIsNotKept() {
        assertNotKept("1-SNAPSHOT", "raw", model("target/repo/g/a/1-SNAPSHOT/a-1-SNAPSHOT.pom"));
    }

    @Test
    void releasedParentFromCheckoutIsNotKept() {
        assertNotKept("1", "raw", model("target/checkout/pom.xml"));
    }

    @Test
    void importedDependencyManagementIsNotKept() {
        assertNotKept("1", "import", new DependencyManagement());
    }

    @Test
    void nothingIsKeptWithoutLocalRepository() {
        assertNothingIsKept(null);
        assertNothingIsKept(new LocalRepository((Path) null));
    }

    @Test
    void nothingIsKeptWithLocalRepositoryInOtherFileSystem() throws IOException {
        URI zip = URI.create("jar:" + tempDir.resolve("repo.zip").toUri());
        try (FileSystem fileSystem = FileSystems.newFileSystem(zip, Collections.singletonMap("create", "true"))) {
            assertNothingIsKept(new LocalRepository(fileSystem.getPath("/repo")));
        }
    }

    private void assertNothingIsKept(LocalRepository repository) {
        ModelCache build = new SnapshotModelCache(globalCache, new MapModelCache(), repository);
        build.put("g", "a", "1", "raw", model("target/repo/g/a/1/a-1.pom"));
        assertNull(newBuild().get("g", "a", "1", "raw"));
    }

    private void assertNotKept(String version, String tag, Object data) {
        ModelCache build = newBuild();
        build.put("g", "a", version, tag, data);
        assertSame(data, build.get("g", "a", version, tag));
        assertNull(newBuild().get("g", "a", version, tag));
    }

    private ModelCache newBuild() {
        return new SnapshotModelCache(globalCache, new MapModelCache(), localRepository);
    }

    private static ModelData model(String file) {
        return new ModelData(new FileModelSource(new File(file)), new Model());
    }

    private static class MapModelCache implements ModelCache {
        private final Map<String, Object> map = new HashMap<>();

        @Override
        public void put(String groupId, String artifactId, String version, String tag, Object data) {
            map.put(groupId + ':' + artifactId + ':' + version + ':' + tag, data);
        }

        @Override
        public Object get(String groupId, String artifactId, String version, String tag) {
            return map.get(groupId + ':' + artifactId + ':' + version + ':' + tag);
        }
    }
}
