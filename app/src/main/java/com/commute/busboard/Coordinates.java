package com.commute.busboard;

import static java.lang.Math.*;

// Adapted from Trackr CoordTransform.kt (MIT, see licenses/Trackr.txt).
final class Coordinates {
    private static final double A = 6378245.0;
    private static final double EE = 0.00669342162296594323;

    static double[] wgsToGcj(double lat, double lon) {
        if (lon < 72.004 || lon > 137.8347 || lat < 0.8293 || lat > 55.8271) {
            return new double[]{lat, lon};
        }
        double x = lon - 105;
        double y = lat - 35;
        double wave = (20 * sin(6 * x * PI) + 20 * sin(2 * x * PI)) * 2 / 3;
        double dLat = -100 + 2 * x + 3 * y + 0.2 * y * y + 0.1 * x * y + 0.2 * sqrt(abs(x));
        dLat += wave + (20 * sin(y * PI) + 40 * sin(y / 3 * PI)) * 2 / 3;
        dLat += (160 * sin(y / 12 * PI) + 320 * sin(y * PI / 30)) * 2 / 3;
        double dLon = 300 + x + 2 * y + 0.1 * x * x + 0.1 * x * y + 0.1 * sqrt(abs(x));
        dLon += wave + (20 * sin(x * PI) + 40 * sin(x / 3 * PI)) * 2 / 3;
        dLon += (150 * sin(x / 12 * PI) + 300 * sin(x / 30 * PI)) * 2 / 3;
        double radLat = toRadians(lat);
        double sinLat = sin(radLat);
        double magic = 1 - EE * sinLat * sinLat;
        double root = sqrt(magic);
        return new double[]{lat + toDegrees(dLat / (A * (1 - EE) / (magic * root))),
                lon + toDegrees(dLon / (A / root * cos(radLat)))};
    }

    static boolean valid(double lat, double lon) {
        return Math.abs(lat) <= 90 && Math.abs(lon) <= 180 && (lat != 0 || lon != 0);
    }
}
