package pl.aerocon.api;

public record LoginRequest(String username, String password, String role) { }
