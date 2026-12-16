package pl.aerocon.api;

import java.util.List;

public record SimulationSnapshot(
        String sessionId,
        boolean running,
        int playbackSpeed,
        double elapsedSeconds,
        String scenario,
        List<FlightSnapshot> flights,
        List<ConflictSnapshot> conflicts
) { }
