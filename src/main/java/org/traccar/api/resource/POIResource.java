/*
 * Copyright 2015 - 2022 Anton Tananaev (anton@traccar.org)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.traccar.api.resource;

import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.traccar.api.BaseObjectResource;
import org.traccar.broadcast.BroadcastService;
import org.traccar.database.MediaManager;
import org.traccar.model.POI;
import org.traccar.session.ConnectionManager;
import org.traccar.session.cache.CacheManager;
import org.traccar.storage.StorageException;
import org.traccar.storage.query.Columns;
import org.traccar.storage.query.Condition;
import org.traccar.storage.query.Request;
import java.util.Collection;


@Path("poi")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
public class POIResource extends BaseObjectResource<POI> {

    @Inject
    private CacheManager cacheManager;

    @Inject
    private ConnectionManager connectionManager;

    @Inject
    private BroadcastService broadcastService;

    @Inject
    private MediaManager mediaManager;

    public POIResource() {
        super(POI.class);
    }

    private static final Logger LOGGER = LoggerFactory.getLogger(POIResource.class);

    @GET
    public Collection<POI> get(
        @QueryParam("north") double north,
        @QueryParam("east") double east,
        @QueryParam("west") double west,
        @QueryParam("south") double south) throws StorageException {
        if (north != 0 && east != 0 && west != 0 && south != 0) {
            return storage.getObjects(POI.class, new Request(new Columns.All(),
                new Condition.And(
                    new Condition.Between5("lat", "south", south, "north", north),
                    new Condition.Between5("lon", "west", west, "east", east)
                )));
        } else {
            return storage.getObjects(POI.class, new Request(new Columns.All()));
        }
    }
}
