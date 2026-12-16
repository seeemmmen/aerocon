package pl.aerocon.api;

import pl.aerocon.model.Operator;

public record LoginResponse(String token, Operator operator) { }
