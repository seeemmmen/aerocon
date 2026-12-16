package pl.aerocon.api;

/** Temporary DTO for recording a conflict from the client until SimulationEngine moves to the server. */
public record RecordConflictRequest(String sourceKey, String callsignA, String callsignB) { }
