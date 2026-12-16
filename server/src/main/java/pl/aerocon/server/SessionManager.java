package pl.aerocon.server;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import pl.aerocon.model.Operator;


public final class SessionManager {


    public record Session(long operatorId, String username, String role) { }

    private final ConcurrentHashMap<String, Session> sessions = new ConcurrentHashMap<>();

    private String extractToken(String authorizationHeader) {
        if (authorizationHeader == null || !authorizationHeader.startsWith("Bearer ")) return null;
        String token = authorizationHeader.substring(7).strip();
        return token.isEmpty() ? null : token;
    }
    public String create(Operator operator) {
        String token = UUID.randomUUID().toString();
        Session session = new Session(operator.id(), operator.username(), operator.role());
        sessions.put(token, session);
        return token;
    }


    public Optional<Session> findByAuthHeader(String authorizationHeader) {
        String token = extractToken(authorizationHeader);
        return token == null ? Optional.empty() : Optional.ofNullable(sessions.get(token));
    }


    public void revokeToken(String token) {
        if (token != null){
            sessions.remove(token);
        }
    }
    public void revokeIfRoleDiffers(long operatorId, String currentRole) {
        sessions.values().removeIf(s -> s.operatorId() == operatorId && !s.role().equals(currentRole));
    }
    public void revokeByAuthHeader(String authorizationHeader){
        String token = extractToken(authorizationHeader);
        revokeToken(token);
    }
    public void revokeByOperatorId(long operatorId) {
        sessions.values().removeIf(s->s.operatorId() == operatorId);
    }
}
