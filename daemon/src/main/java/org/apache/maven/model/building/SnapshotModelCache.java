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

import java.nio.file.Path;
import java.util.Objects;

import org.eclipse.aether.repository.LocalRepository;

/**
 * Keeps the raw models of released parents from the local repository in a cache that lives as long as the daemon, and
 * everything else in the cache of the current build.
 * <p>
 * This class is in the package of the model builder because {@link ModelData} is not public.
 */
public class SnapshotModelCache implements ModelCache {

    private final ModelCache globalCache;
    private final ModelCache reactorCache;
    private final Path localRepository;

    public SnapshotModelCache(ModelCache globalCache, ModelCache reactorCache, LocalRepository localRepository) {
        this.globalCache = Objects.requireNonNull(globalCache);
        this.reactorCache = Objects.requireNonNull(reactorCache);
        // a plugin may pass a session without a local repository, or with one that has no path
        Path basePath = localRepository != null ? localRepository.getBasePath() : null;
        this.localRepository = basePath != null ? normalize(basePath) : null;
    }

    @Override
    public void put(String groupId, String artifactId, String version, String tag, Object data) {
        ModelCache cache = isReleasedVersion(version) && isFromLocalRepository(data) ? globalCache : reactorCache;
        cache.put(groupId, artifactId, version, tag, data);
    }

    @Override
    public Object get(String groupId, String artifactId, String version, String tag) {
        Object data = reactorCache.get(groupId, artifactId, version, tag);
        return data == null && isReleasedVersion(version) ? globalCache.get(groupId, artifactId, version, tag) : data;
    }

    private static boolean isReleasedVersion(String version) {
        return !version.contains("SNAPSHOT") && !version.contains("${");
    }

    /**
     * A POM in a checkout can change between two builds. An imported dependencyManagement may be from a checkout as
     * well, but it does not tell where it is from.
     */
    private boolean isFromLocalRepository(Object data) {
        if (localRepository == null || !(data instanceof ModelData)) {
            return false;
        }
        ModelSource source = ((ModelData) data).getSource();
        return source instanceof FileModelSource
                && normalize(((FileModelSource) source).getPomFile().toPath()).startsWith(localRepository);
    }

    private static Path normalize(Path path) {
        return path.toAbsolutePath().normalize();
    }
}
