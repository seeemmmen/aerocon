package pl.aerocon.api;

public record GenerateTrafficRequest(
        String scenario,
        int count,
        boolean injectConflict,
        boolean randomizeAltitudes,
        boolean commercial,
        boolean clearExisting
) { }
