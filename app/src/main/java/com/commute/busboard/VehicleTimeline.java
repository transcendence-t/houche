package com.commute.busboard;

import com.commute.busboard.TransitSource.Stop;
import com.commute.busboard.TransitSource.Vehicle;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

final class VehicleTimeline {
    static final class Position {
        final Stop stop, previous;
        int inbound, parked;

        Position(Stop stop, Stop previous) {
            this.stop = stop;
            this.previous = previous;
        }
    }

    private final Map<Integer, Position> positions = new HashMap<>();

    VehicleTimeline(List<Stop> stops, List<Vehicle> vehicles) {
        Stop previous = null;
        for (Stop stop : stops) {
            positions.put(stop.order, new Position(stop, previous));
            previous = stop;
        }
        for (Vehicle vehicle : vehicles) {
            Position position = at(vehicle.order);
            if (position == null) continue;
            if (vehicle.arrived) position.parked++;
            else if (position.previous != null) position.inbound++;
        }
    }

    Position at(int order) {
        return positions.get(order);
    }
}
