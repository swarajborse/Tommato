package com.tomato.rider.redis;

import com.tomato.common.exception.ServiceUnavailableException;
import com.tomato.rider.config.RiderLocationProperties;
import com.tomato.rider.enums.RiderAvailabilityStatus;
import com.tomato.rider.service.RiderLocationStore;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.geo.Distance;
import org.springframework.data.geo.GeoResult;
import org.springframework.data.geo.GeoResults;
import org.springframework.data.geo.Metrics;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.connection.RedisGeoCommands;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.domain.geo.GeoReference;
import org.springframework.stereotype.Component;

@Component
public class RedisRiderLocationStore implements RiderLocationStore {

    private static final Logger log = LoggerFactory.getLogger(RedisRiderLocationStore.class);

    // Web Mercator (EPSG:3857) latitude ceiling accepted by Redis GEOADD
    private static final double MIN_GEO_LAT = -85.05112878d;
    private static final double MAX_GEO_LAT = 85.05112878d;

    private static final DefaultRedisScript<Long> UPSERT_LOCATION_SCRIPT = createLongScript("""
            redis.call('GEOADD', KEYS[1], ARGV[1], ARGV[2], ARGV[3])
            redis.call('ZADD', KEYS[2], ARGV[4], ARGV[3])
            redis.call('HSET', KEYS[3], ARGV[3], ARGV[5])
            return 1
            """);

    @SuppressWarnings("rawtypes")
    private static final DefaultRedisScript<List> SWEEP_EXPIRED_SCRIPT = createListScript("""
            local expired = redis.call('ZRANGEBYSCORE', KEYS[1], '-inf', ARGV[1])
            for i = 1, #expired do
                local id = expired[i]
                redis.call('ZREM', KEYS[1], id)
                redis.call('ZREM', KEYS[2], id)
                redis.call('HSET', KEYS[3], id, 'OFFLINE')
            end
            return expired
            """);

    private static final DefaultRedisScript<Long> EVICT_RIDER_SCRIPT = createLongScript("""
            redis.call('ZREM', KEYS[1], ARGV[1])
            redis.call('ZREM', KEYS[2], ARGV[1])
            redis.call('HSET', KEYS[3], ARGV[1], 'OFFLINE')
            return 1
            """);

    private final StringRedisTemplate redisTemplate;
    private final RiderLocationProperties properties;

    public RedisRiderLocationStore(StringRedisTemplate redisTemplate, RiderLocationProperties properties) {
        this.redisTemplate = redisTemplate;
        this.properties = properties;
    }

    @Override
    public void upsertLocation(
            UUID riderId,
            double latitude,
            double longitude,
            Instant lastSeenAt,
            RiderAvailabilityStatus status
    ) {
        double safeGeoLat = clampGeoLat(latitude);
        executeRedis("upsertLocation", () -> redisTemplate.execute(
                UPSERT_LOCATION_SCRIPT,
                List.of(properties.geoKey(), properties.lastSeenKey(), properties.availabilityKey()),
                Double.toString(longitude),
                Double.toString(safeGeoLat),
                riderId.toString(),
                Long.toString(lastSeenAt.toEpochMilli()),
                status.name()
        ));
    }

    @Override
    public Optional<GeoCoordinate> getLocation(UUID riderId) {
        List<Point> points = executeRedis("getLocation", () ->
                redisTemplate.opsForGeo().position(properties.geoKey(), riderId.toString()));
        if (points == null || points.isEmpty() || points.get(0) == null) {
            return Optional.empty();
        }
        Point point = points.get(0);
        return Optional.of(new GeoCoordinate(point.getY(), point.getX()));
    }

    @Override
    public Optional<Instant> getLastSeen(UUID riderId) {
        Double score = executeRedis("getLastSeen", () ->
                redisTemplate.opsForZSet().score(properties.lastSeenKey(), riderId.toString()));
        if (score == null) {
            return Optional.empty();
        }
        return Optional.of(Instant.ofEpochMilli(score.longValue()));
    }

    @Override
    public Optional<RiderAvailabilityStatus> getAvailability(UUID riderId) {
        Object value = executeRedis("getAvailability", () ->
                redisTemplate.opsForHash().get(properties.availabilityKey(), riderId.toString()));
        return parseAvailability(value);
    }

    @Override
    public Map<UUID, Instant> getLastSeenBatch(Collection<UUID> riderIds) {
        if (riderIds == null || riderIds.isEmpty()) {
            return Map.of();
        }
        List<UUID> idList = List.copyOf(riderIds);
        byte[] lastSeenKeyBytes = properties.lastSeenKey().getBytes(StandardCharsets.UTF_8);

        List<Object> scores = executeRedis("getLastSeenBatch", () ->
                redisTemplate.executePipelined((RedisCallback<Object>) connection -> {
                    for (UUID id : idList) {
                        connection.zSetCommands().zScore(
                                lastSeenKeyBytes,
                                id.toString().getBytes(StandardCharsets.UTF_8)
                        );
                    }
                    return null;
                }));

        Map<UUID, Instant> result = new HashMap<>(idList.size());
        if (scores != null) {
            for (int i = 0; i < Math.min(idList.size(), scores.size()); i++) {
                Object score = scores.get(i);
                if (score instanceof Number num) {
                    result.put(idList.get(i), Instant.ofEpochMilli(num.longValue()));
                }
            }
        }
        return result;
    }

    @Override
    public Map<UUID, RiderAvailabilityStatus> getAvailabilityBatch(Collection<UUID> riderIds) {
        if (riderIds == null || riderIds.isEmpty()) {
            return Map.of();
        }
        List<UUID> idList = List.copyOf(riderIds);
        List<Object> fields = new ArrayList<>(idList.size());
        for (UUID id : idList) {
            fields.add(id.toString());
        }

        List<Object> values = executeRedis("getAvailabilityBatch", () ->
                redisTemplate.opsForHash().multiGet(properties.availabilityKey(), fields));

        Map<UUID, RiderAvailabilityStatus> result = new HashMap<>(idList.size());
        if (values != null) {
            for (int i = 0; i < Math.min(idList.size(), values.size()); i++) {
                int idx = i;
                parseAvailability(values.get(i)).ifPresent(st -> result.put(idList.get(idx), st));
            }
        }
        return result;
    }

    @Override
    public List<NearbyGeoMatch> findNearby(double latitude, double longitude, double radiusKm, int limit) {
        double safeGeoLat = clampGeoLat(latitude);
        RedisGeoCommands.GeoSearchCommandArgs args = RedisGeoCommands.GeoSearchCommandArgs.newGeoSearchArgs()
                .includeCoordinates()
                .includeDistance()
                .sortAscending()
                .limit(limit);

        GeoResults<RedisGeoCommands.GeoLocation<String>> results = executeRedis("findNearby", () ->
                redisTemplate.opsForGeo().search(
                        properties.geoKey(),
                        GeoReference.fromCoordinate(longitude, safeGeoLat),
                        new Distance(radiusKm, Metrics.KILOMETERS),
                        args
                ));
        if (results == null) {
            return List.of();
        }

        List<NearbyGeoMatch> matches = new ArrayList<>();
        for (GeoResult<RedisGeoCommands.GeoLocation<String>> entry : results) {
            RedisGeoCommands.GeoLocation<String> content = entry.getContent();
            Point point = content.getPoint();
            if (point == null) {
                continue;
            }
            UUID riderId = UUID.fromString(content.getName());
            double distanceKm = entry.getDistance() != null ? entry.getDistance().getValue() : 0.0;
            matches.add(new NearbyGeoMatch(riderId, point.getY(), point.getX(), distanceKm));
        }
        return matches;
    }

    @Override
    public List<UUID> sweepExpiredRiders(Instant cutoffInclusive) {
        @SuppressWarnings("rawtypes")
        List rawExpired = executeRedis("sweepExpiredRiders", () -> redisTemplate.execute(
                SWEEP_EXPIRED_SCRIPT,
                List.of(properties.lastSeenKey(), properties.geoKey(), properties.availabilityKey()),
                Long.toString(cutoffInclusive.toEpochMilli())
        ));
        if (rawExpired == null || rawExpired.isEmpty()) {
            return List.of();
        }
        List<UUID> expiredIds = new ArrayList<>(rawExpired.size());
        for (Object item : rawExpired) {
            if (item != null) {
                expiredIds.add(UUID.fromString(item.toString()));
            }
        }
        return expiredIds;
    }

    @Override
    public void markOfflineAndEvict(UUID riderId) {
        executeRedis("markOfflineAndEvict", () -> redisTemplate.execute(
                EVICT_RIDER_SCRIPT,
                List.of(properties.lastSeenKey(), properties.geoKey(), properties.availabilityKey()),
                riderId.toString()
        ));
    }

    @Override
    public void updateAvailabilityOnly(UUID riderId, RiderAvailabilityStatus status) {
        executeRedis("updateAvailabilityOnly", () -> {
            redisTemplate.opsForHash().put(properties.availabilityKey(), riderId.toString(), status.name());
            return null;
        });
    }

    private Optional<RiderAvailabilityStatus> parseAvailability(Object raw) {
        if (raw == null) {
            return Optional.empty();
        }
        try {
            return Optional.of(RiderAvailabilityStatus.valueOf(raw.toString()));
        } catch (IllegalArgumentException ex) {
            return Optional.empty();
        }
    }

    private double clampGeoLat(double latitude) {
        return Math.max(MIN_GEO_LAT, Math.min(MAX_GEO_LAT, latitude));
    }

    private <T> T executeRedis(String operation, Supplier<T> action) {
        try {
            return action.get();
        } catch (DataAccessException ex) {
            log.warn("Redis location operation failed [{}]: {}", operation, ex.getClass().getSimpleName());
            throw new ServiceUnavailableException("Rider location store is temporarily unavailable");
        }
    }

    private static DefaultRedisScript<Long> createLongScript(String lua) {
        DefaultRedisScript<Long> script = new DefaultRedisScript<>();
        script.setScriptText(lua);
        script.setResultType(Long.class);
        return script;
    }

    @SuppressWarnings("rawtypes")
    private static DefaultRedisScript<List> createListScript(String lua) {
        DefaultRedisScript<List> script = new DefaultRedisScript<>();
        script.setScriptText(lua);
        script.setResultType(List.class);
        return script;
    }
}
