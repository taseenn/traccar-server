/*
 * Copyright 2012 - 2017 Anton Tananaev (anton@traccar.org)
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
package org.traccar.geocoder;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.traccar.database.StatisticsManager;
import org.traccar.model.POI;
import org.traccar.storage.Storage;
import org.traccar.storage.StorageException;
import org.traccar.storage.query.Columns;
import org.traccar.storage.query.Request;

import java.util.AbstractMap;

import java.util.Map;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.ArrayList;

public class LocalGeocoder implements Geocoder {
    private static class Waypoint {
        private String address;
        private Double distance;

           Waypoint(String address, double distance) {
            this.address = address;
            this.distance = distance;
        }

        public String getAddress() {
            return address;
        }

        public void setAddress(String address) {
            this.address = address;
        }

        public Double getDistance() {
            return distance;
        }

        public void setDistance(Double distance) {
            this.distance = distance;
        }

        @Override
        public String toString() {
            return "Address: " + address + " Distance: " + distance;
        }

        public String getFormattedAddress() {
            double dist = Math.round(distance * 100) / 100d;
            return  dist + " Km from " + address;
        }
    }
    private Collection<POI> pois;
    private final Storage storage;
    private Map<Map.Entry<Double, Double>, String> cache;
    private StatisticsManager statisticsManager;
    private static final Logger LOGGER = LoggerFactory.getLogger(LocalGeocoder.class);

    public LocalGeocoder(int cacheSize, Storage storage) {
        this.storage = storage;
        if (cacheSize > 0) {
            this.cache = Collections.synchronizedMap(new LinkedHashMap<>() {
                @Override
                protected boolean removeEldestEntry(Map.Entry eldest) {
                    return size() > cacheSize;
                }
            });
        }
    }

    @Override
    public String getAddress(final double latitude, final double longitude, final ReverseGeocoderCallback callback) {
        if (cache != null) {
            String cachedAddress = cache.get(new AbstractMap.SimpleImmutableEntry<>(latitude, longitude));
            if (cachedAddress != null) {
                if (callback != null) {
                    callback.onSuccess(cachedAddress);
                }
                return cachedAddress;
            }
        }
        if (statisticsManager != null) {
            statisticsManager.registerGeocoderRequest();
        }
        if (pois == null) {
            LOGGER.info("Refreshing POIs data...");
            try {
                pois = storage.getObjects(POI.class, new Request(new Columns.All()));
            } catch (StorageException e) {
                LOGGER.error(e.toString());
            }
        }

        String address = null;

         if (!pois.isEmpty()) {
            ArrayList<Waypoint> waypoints = new ArrayList<>();
            ArrayList<Double> distances = new ArrayList<>();
            for (POI poi : pois) {
                double lon = poi.getLon();
                double lat = poi.getLat();
                double distance = (((Math.acos(Math.sin((latitude * Math.PI / 180)) * Math.sin((lat * Math.PI / 180))
                    + Math.cos((latitude * Math.PI / 180)) * Math.cos((lat * Math.PI / 180))
                    * Math.cos(((longitude - lon) * Math.PI / 180)))) * 180 / Math.PI) * 60 * 1.1515 * 1.609344);
                distances.add(distance);
                waypoints.add(new Waypoint(poi.getAddress(), distance));
            }
            Collections.sort(distances);
            double shortestDistance = distances.get(0);

             for (Waypoint waypoint : waypoints) {
                 if (shortestDistance == waypoint.getDistance()) {
                     address = waypoint.getFormattedAddress();
                 }
             }
        }

        if (address != null) {
            if (cache != null) {
                cache.put(new AbstractMap.SimpleImmutableEntry<>(latitude, longitude), address);
            }
            if (callback != null) {
                callback.onSuccess(address);
            }
            return address;
        } else {
            String msg = "Empty address. Error: Could not find address from local database.";
            if (callback != null) {
                callback.onFailure(new RuntimeException(msg));
            } else {
                LOGGER.warn(msg);
            }
        }
        return null;
    }

    @Override
    public void setStatisticsManager(StatisticsManager statisticsManager) {
        this.statisticsManager = statisticsManager;
    }
}
