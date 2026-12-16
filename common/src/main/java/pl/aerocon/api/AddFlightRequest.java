package pl.aerocon.api;

public record AddFlightRequest(
        String callsign,
        String airline,
        String type,
        String origin,
        String destination,
        int altitudeFt,
        int speedKt,
        int headingDeg,
        String squawk,
        double xNm,
        double zNm,
        boolean destinationInsideRadar,
        double destXNm,
        double destZNm
) { }
