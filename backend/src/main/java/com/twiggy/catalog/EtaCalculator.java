package com.twiggy.catalog;

public final class EtaCalculator {
    private static final double EARTH_RADIUS_KM = 6371.0;

    private EtaCalculator() {}

    public static double haversineKm(double lat1, double lng1, double lat2, double lng2) {
        double dLat = Math.toRadians(lat2 - lat1);
        double dLng = Math.toRadians(lng2 - lng1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLng / 2) * Math.sin(dLng / 2);
        double c = 2 * Math.asin(Math.sqrt(a));
        return EARTH_RADIUS_KM * c;
    }

    public static int travelMinutes(double lat1, double lng1, double lat2, double lng2) {
        double km = haversineKm(lat1, lng1, lat2, lng2);
        return Math.max(5, (int) Math.ceil(km * 2.5));
    }

    public static int totalEtaMinutes(int maxPrepMinutes, double lat1, double lng1, double lat2, double lng2) {
        return maxPrepMinutes + travelMinutes(lat1, lng1, lat2, lng2);
    }
}
