package pl.aerocon.api;

public record BlackBoxSessionInfo(String sessionId, long sizeBytes, String lastModifiedUtc) { }
