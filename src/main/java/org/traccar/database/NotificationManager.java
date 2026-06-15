/*
 * Copyright 2016 - 2026 Anton Tananaev (anton@traccar.org)
 * Copyright 2016 - 2018 Andrey Kunitsyn (andrey@traccar.org)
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
package org.traccar.database;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.traccar.config.Config;
import org.traccar.config.Keys;
import org.traccar.forward.EventData;
import org.traccar.forward.EventForwarder;
import org.traccar.geocoder.Geocoder;
import org.traccar.helper.DateUtil;
import org.traccar.model.Calendar;
import org.traccar.model.Device;
import org.traccar.model.Event;
import org.traccar.model.Geofence;
import org.traccar.model.Maintenance;
import org.traccar.model.Position;
import org.traccar.notification.MessageException;
import org.traccar.notification.NotificationMessage;
import org.traccar.notification.NotificatorManager;
import org.traccar.session.cache.CacheManager;
import org.traccar.storage.Storage;
import org.traccar.storage.StorageException;
import org.traccar.storage.query.Columns;
import org.traccar.storage.query.Condition;
import org.traccar.storage.query.Request;

import jakarta.annotation.Nullable;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Set;
import java.util.Timer;
import java.util.TimerTask;
import java.util.concurrent.TimeUnit;

@Singleton
public class NotificationManager {

    private static final Logger LOGGER = LoggerFactory.getLogger(NotificationManager.class);
    private static final String ATTRIBUTE_DEVICE_UPDATE_MESSAGE_PERIOD = "updateMessagePeriod";

    private final Storage storage;
    private final CacheManager cacheManager;
    private final EventForwarder eventForwarder;
    private final NotificatorManager notificatorManager;
    private final Geocoder geocoder;

    private final boolean geocodeOnRequest;
    private final long timeThreshold;
    private final Set<Long> blockedUsers = new HashSet<>();
    private final Map<Long, Timer> timers = new HashMap<>();

    @Inject
    public NotificationManager(
        Config config, Storage storage, CacheManager cacheManager, @Nullable EventForwarder eventForwarder,
        NotificatorManager notificatorManager, @Nullable Geocoder geocoder) {
        this.storage = storage;
        this.cacheManager = cacheManager;
        this.eventForwarder = eventForwarder;
        this.notificatorManager = notificatorManager;
        this.geocoder = geocoder;
        geocodeOnRequest = config.getBoolean(Keys.GEOCODER_ON_REQUEST);
        timeThreshold = config.getLong(Keys.NOTIFICATOR_TIME_THRESHOLD);
        String blockedUsersString = config.getString(Keys.NOTIFICATION_BLOCK_USERS);
        if (blockedUsersString != null) {
            for (String userIdString : blockedUsersString.split(",")) {
                blockedUsers.add(Long.parseLong(userIdString));
            }
        }
    }

    private void updateEvent(Event event, Position position) {
        try {
            event.setId(storage.addObject(event, new Request(new Columns.Exclude("id"))));
        } catch (StorageException error) {
            LOGGER.warn("Event save error", error);
        }

        forwardEvent(event, position);

        if (System.currentTimeMillis() - event.getEventTime().getTime() > timeThreshold) {
            LOGGER.info("Skipping notifications for old event");
            return;
        }

        var notifications = cacheManager.getDeviceNotifications(event.getDeviceId()).stream()
            .filter(notification -> notification.getType().equals(event.getType()))
            .filter(notification -> {
                if (event.getType().equals(Event.TYPE_ALARM)) {
                    String alarmsAttribute = notification.getString("alarms");
                    if (alarmsAttribute != null) {
                        return Arrays.asList(alarmsAttribute.split(","))
                            .contains(event.getString(Position.KEY_ALARM));
                    }
                    return false;
                }
                return true;
            })
            .filter(notification -> {
                String geofenceIdsString = notification.getString("geofenceIds");
                if (geofenceIdsString != null) {
                    return Arrays.stream(geofenceIdsString.split(",")).map(Long::parseLong)
                        .anyMatch(geofenceId -> geofenceId == event.getGeofenceId());
                }
                return true;
            })
            .filter(notification -> {
                long calendarId = notification.getCalendarId();
                Calendar calendar = calendarId != 0 ? cacheManager.getObject(Calendar.class, calendarId) : null;
                return calendar == null || calendar.checkMoment(event.getEventTime());
            })
            .toList();

        Device device = cacheManager.getObject(Device.class, event.getDeviceId());
        LOGGER.info(
            "Event id: {}, time: {}, type: {}, notifications: {}",
            device.getUniqueId(),
            DateUtil.formatDate(event.getEventTime(), false),
            event.getType(),
            notifications.size());

        if (!notifications.isEmpty()) {
            if (position != null && position.getAddress() == null && geocodeOnRequest && geocoder != null) {
                String address = geocoder.getAddress(position.getLatitude(), position.getLongitude(), null);
                position.setAddress(address);
            }

            notifications.forEach(notification -> {
                cacheManager.getNotificationUsers(notification.getId(), event.getDeviceId()).forEach(user -> {
                    String sentTo = event.getString("sentTo");
                    event.set("sentTo", sentTo == null ? user.getName() : sentTo + "," + user.getName());
                    if (blockedUsers.contains(user.getId())) {
                        LOGGER.info("User {} notification blocked", user.getId());
                        return;
                    }
                    for (String notificator : notification.getNotificatorsTypes()) {
                        try {
                            NotificationMessage message = notificatorManager.getNotificator(notificator)
                                .send(null, user, event, position);
                            if (message != null) {
                                String sentBy = event.getString("sentBy");
                                event.set("sentBy", sentBy == null ? notificator : sentBy + "," + notificator);
                            }
                        } catch (MessageException exception) {
                            LOGGER.warn("Notification failed", exception);
                        }
                    }
                });
            });
            if (position != null) {
                event.set("address", position.getAddress());
            }

            try {
                storage.updateObject(event, new Request(new Columns.Include("attributes"),
                    new Condition.Equals("id", event.getId())));
            } catch (StorageException error) {
                LOGGER.warn("SentNotification save error", error);
            }
        }

        scheduleUpdateMessage(event);
        updateEngineStatus(event);
    }

    private void forwardEvent(Event event, Position position) {
        if (eventForwarder != null) {
            EventData eventData = new EventData();
            eventData.setEvent(event);
            eventData.setPosition(position);
            eventData.setDevice(cacheManager.getObject(Device.class, event.getDeviceId()));
            if (event.getGeofenceId() != 0) {
                eventData.setGeofence(cacheManager.getObject(Geofence.class, event.getGeofenceId()));
            }
            if (event.getMaintenanceId() != 0) {
                eventData.setMaintenance(cacheManager.getObject(Maintenance.class, event.getMaintenanceId()));
            }
            eventForwarder.forward(eventData, (success, throwable) -> {
                if (!success) {
                    LOGGER.warn("Event forwarding failed", throwable);
                }
            });
        }
    }

    public void updateEvents(Map<Event, Position> events) {
        for (Entry<Event, Position> entry : events.entrySet()) {
            Event event = entry.getKey();
            Position position = entry.getValue();
            var key = new Object();
            try {
                cacheManager.addDevice(event.getDeviceId(), key);
                updateEvent(event, position);
            } catch (Exception e) {
                throw new RuntimeException(e);
            } finally {
                cacheManager.removeDevice(event.getDeviceId(), key);
            }
        }
    }

    private void scheduleUpdateMessage(Event event) {
        Device device = cacheManager.getObject(Device.class, event.getDeviceId());
        String updateMessagePeriodText = device.getString(ATTRIBUTE_DEVICE_UPDATE_MESSAGE_PERIOD);
        if (updateMessagePeriodText == null || updateMessagePeriodText.isEmpty()) {
            return;
        }
        updateTimer(Long.parseLong(updateMessagePeriodText), event);
    }

    private void updateTimer(long updateMessagePeriod, Event event) {
        if (timers.containsKey(event.getDeviceId())) {
            Timer timer = timers.get(event.getDeviceId());
            timer.cancel();
            timer.purge();
            timers.remove(event.getDeviceId());
        }

        Timer timer = new Timer();
        Date updateMessageEventTime = new Date(event.getEventTime().getTime()
            + TimeUnit.MINUTES.toMillis(updateMessagePeriod));
        timer.schedule(new UpdateMessageTask(event.getDeviceId()), updateMessageEventTime);
        timers.put(event.getDeviceId(), timer);
    }

    private class UpdateMessageTask extends TimerTask {
        private long deviceId;

         UpdateMessageTask(long deviceId) {
            this.deviceId = deviceId;
        }

        @Override
        public void run() {
            timers.remove(deviceId);
            try {
                cacheManager.addDevice(deviceId, new Object());
                Device device = cacheManager.getObject(Device.class, deviceId);
                Date lastUpdate = device.getLastUpdate();
                long twoHoursBefore = System.currentTimeMillis() - TimeUnit.HOURS.toMillis(2);
                if (lastUpdate != null && lastUpdate.getTime() > twoHoursBefore) {

                    Position position = storage.getObject(Position.class, new Request(
                        new Columns.All(), new Condition.Equals("id", device.getPositionId())));
                    Event event = new Event(Event.TYPE_UPDATE_MESSAGE, deviceId);
                    event.setPositionId(position.getId());
                    updateEvent(event, position);
                }
            } catch (StorageException e) {
                throw new RuntimeException(e);
            } catch (Exception e) {
                throw new RuntimeException(e);
            } finally {
                cacheManager.removeDevice(deviceId,  new Object());
            }
        }
    }

    private void updateEngineStatus(Event event) {
        if (event.getType().equals(Event.TYPE_COMMAND_RESULT)) {
            Device device = cacheManager.getObject(Device.class, event.getDeviceId());
            switch (event.getString(Position.KEY_RESULT)) {
                case "stop oil ok":
                case "Cut off the fuel supply: Success!":
                case "DYD=Success!":
                    device.set("engineStatus", false);
                    break;
                case "supply oil ok":
                case "Restore fuel supply:Success!":
                case "HFYD=Success!":
                    device.set("engineStatus", true);
                    break;
                default:
                    break;
            }
            device.set("engineStatusChangeTime", event.getEventTime().toString());
            try {
                storage.updateObject(device, new Request(new Columns.Include("attributes"),
                    new Condition.Equals("id", device.getId())));
            } catch (StorageException error) {
                LOGGER.warn("Engine status update error", error);
            }
        }
    }
}
