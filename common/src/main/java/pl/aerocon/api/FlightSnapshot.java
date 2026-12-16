package pl.aerocon.api;

public record FlightSnapshot(
        String callsign,
        String airline,
        String type,
        String origin,
        String destination,
        String squawk,
        double xNm,
        double zNm,
        int altitudeFt,
        int speedKt,
        int headingDeg,
        int verticalRateFpm,
        boolean destinationInsideRadar,
        double destXNm,
        double destZNm,
        Integer assignedHeadingDeg,
        String phase,
        boolean conflict
) {
    public String flightLevel() {
        return "FL" + altitudeFt / 100;
    }
}
