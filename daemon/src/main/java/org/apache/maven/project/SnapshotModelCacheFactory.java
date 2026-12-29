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
package org.apache.maven.project;

import javax.inject.Inject;
import javax.inject.Named;
import javax.inject.Singleton;

import org.apache.maven.model.building.ModelCache;
import org.apache.maven.model.building.SnapshotModelCache;
import org.apache.maven.repository.internal.DefaultModelCacheFactory;
import org.apache.maven.repository.internal.ModelCacheFactory;
import org.eclipse.aether.DefaultRepositoryCache;
import org.eclipse.aether.DefaultRepositorySystemSession;
import org.eclipse.aether.RepositorySystemSession;
import org.eclipse.sisu.Priority;

import static org.mvndaemon.mvnd.common.Environment.MVND_NO_MODEL_CACHE;

@Singleton
@Named
@Priority(10)
public class SnapshotModelCacheFactory implements ModelCacheFactory {

    private final ModelCacheFactory factory;
    private final ModelCache globalCache;

    @Inject
    public SnapshotModelCacheFactory(DefaultModelCacheFactory factory) {
        this.factory = factory;
        DefaultRepositorySystemSession session = new DefaultRepositorySystemSession();
        session.setCache(new DefaultRepositoryCache());
        this.globalCache = factory.createCache(session);
    }

    @Override
    public ModelCache createCache(RepositorySystemSession session) {
        boolean noModelCache =
                Boolean.parseBoolean(MVND_NO_MODEL_CACHE.asOptional().orElse(MVND_NO_MODEL_CACHE.getDefault()));
        ModelCache reactorCache = factory.createCache(session);
        ModelCache globalCache = noModelCache ? reactorCache : this.globalCache;
        return new SnapshotModelCache(globalCache, reactorCache, session.getLocalRepository());
    }
}
