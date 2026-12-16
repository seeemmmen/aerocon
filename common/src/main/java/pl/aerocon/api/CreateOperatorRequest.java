package pl.aerocon.api;

public record CreateOperatorRequest(
        String name,
        String username,
        String email,
        String role,
        boolean enabled,
        String clearance,
        String password
) { }
