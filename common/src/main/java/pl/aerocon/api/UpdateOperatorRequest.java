package pl.aerocon.api;

public record UpdateOperatorRequest(
        String name,
        String username,
        String email,
        String role,
        boolean enabled,
        String clearance,
        String newPassword
) { }
