package pl.aerocon.api;

/** Standard JSON error response returned by the server. */
public record ApiError(String message) { }
