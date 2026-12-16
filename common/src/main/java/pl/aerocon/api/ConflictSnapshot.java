package pl.aerocon.api;

public record ConflictSnapshot(
        long incidentId,
        String callsignA,
        String callsignB,
        int timeToCpaSec,
        double minHorizontalNm,
        int minVerticalFt,
        double cpaXNm,
        double cpaZNm,
        boolean acknowledged
) { }
