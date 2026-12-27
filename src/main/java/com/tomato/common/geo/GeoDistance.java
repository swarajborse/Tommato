package com.tomato.common.geo;

/**
 * Shared spherical geometry helpers (Haversine great-circle distance).
 */
public final class GeoDistance {

    private static final double EARTH_RADIUS_KM = 6371.0088;

    private GeoDistance() {
    }

    public static boolean isValidCoordinate(Double lat, Double lng) {
        return lat != null
                && lng != null
                && Double.isFinite(lat)
                && Double.isFinite(lng)
                && lat >= -90.0
                && lat <= 90.0
                && lng >= -180.0
                && lng <= 180.0;
    }

    public static double haversineKm(double lat1, double lng1, double lat2, double lng2) {
        if (!isValidCoordinate(lat1, lng1) || !isValidCoordinate(lat2, lng2)) {
            throw new IllegalArgumentException("Coordinates must be valid latitude [-90,90] and longitude [-180,180]");
        }
        double latDistanceRad = Math.toRadians(lat2 - lat1);
        double lonDistanceRad = Math.toRadians(lng2 - lng1);
        double a = Math.sin(latDistanceRad / 2.0) * Math.sin(latDistanceRad / 2.0)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(lonDistanceRad / 2.0) * Math.sin(lonDistanceRad / 2.0);
        double clampedA = Math.min(1.0, Math.max(0.0, a));
        double c = 2.0 * Math.atan2(Math.sqrt(clampedA), Math.sqrt(1.0 - clampedA));
        return EARTH_RADIUS_KM * c;
    }
}
