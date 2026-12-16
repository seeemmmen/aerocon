package pl.aerocon.server;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import io.javalin.Javalin;
import io.javalin.http.Context;
import io.javalin.http.ForbiddenResponse;
import io.javalin.http.UnauthorizedResponse;
import io.javalin.json.JavalinJackson;
import pl.aerocon.api.*;
import pl.aerocon.data.AeroconRepository;
import pl.aerocon.data.DataAccessException;
import pl.aerocon.data.DatabaseConfig;
import pl.aerocon.data.JdbcAeroconRepository;
import pl.aerocon.model.Operator;

import java.util.Arrays;
import java.util.Map;
import java.util.Optional;

public final class AeroconServer {
    private static final int DEFAULT_PORT = 7070;

    private final AeroconRepository repository;
    private final SessionManager sessions;

    public AeroconServer(AeroconRepository repository, SessionManager sessions) {
        this.repository = repository;
        this.sessions = sessions;
    }

    public static void main(String[] args) {
        DatabaseConfig config = DatabaseConfig.load();
        JdbcAeroconRepository repository = new JdbcAeroconRepository(config);
        repository.initialize();
        SessionManager sessions = new SessionManager();
        AeroconServer server = new AeroconServer(repository, sessions);
        server.createApp().start(DEFAULT_PORT);

    }

    public Javalin createApp() {
        ObjectMapper mapper = new ObjectMapper()
                .registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

        Javalin app = Javalin.create(config -> config.jsonMapper(new JavalinJackson(mapper, false)));

        app.exception(DataAccessException.class, (ex, ctx) ->
                ctx.status(400).json(new ApiError(ex.getMessage())));

        app.get("/api/health", ctx -> ctx.json(Map.of("status", "ok")));
        app.post("/api/auth/login", ctx -> {
            LoginRequest req = ctx.bodyAsClass(LoginRequest.class);
            char[] password = req.password() == null ? new char[0] : req.password().toCharArray();
            Optional<Operator> authenticated;

            try{
                authenticated = repository.authenticate(req.username(),password, req.role());
            }
            finally {
                Arrays.fill(password, '\0');
            }
            if (authenticated.isEmpty()) {
                ctx.status(401).json(new ApiError("Invalid credentials or role, or account is disabled."));
                return;
            }
            Operator operator = authenticated.get();
            String token = sessions.create(operator);
            ctx.json(new LoginResponse(token, operator));
        });

        app.post("/api/auth/logout", ctx -> {

            sessions.revokeByAuthHeader(ctx.header("Authorization"));
            ctx.status(204);

        });

        app.get("/api/operators", ctx -> {
            requireSession(ctx, "Admin");
            ctx.json(repository.findOperators());
        });
        app.post("/api/operators", ctx -> {
            requireSession(ctx, "Admin");
            CreateOperatorRequest req = ctx.bodyAsClass(CreateOperatorRequest.class);
            char[] password = req.password() == null ? new char[0] : req.password().toCharArray();
            Operator created;
            try {
                created = repository.createOperator(
                        req.name(), req.username(), req.email(),
                        req.role(), req.enabled(), req.clearance(), password
                );
            } finally {
                Arrays.fill(password, '\0');
            }
            ctx.status(201).json(created);
        });
        app.put("/api/operators/{id}", ctx -> {
            requireSession(ctx,"Admin");
            UpdateOperatorRequest req = ctx.bodyAsClass(UpdateOperatorRequest.class);
            long id = ctx.pathParamAsClass("id", Long.class).get();
            char[] password = req.newPassword() == null ? new char[0] : req.newPassword().toCharArray();
            String oldRole = req.role();
            Operator updated;
            try {
                updated = repository.updateOperator(id, req.name(), req.username(), req.email(),
                        req.role(), req.enabled(), req.clearance(), password);
            }finally {
                Arrays.fill(password, '\0');
            }
            if (!updated.enabled()){
                sessions.revokeByOperatorId(id);
            }
            else{sessions.revokeIfRoleDiffers(id, updated.role());}
            ctx.json(updated);
        });
        app.delete("/api/operators/{id}", ctx -> {
            requireSession(ctx,"Admin");
            long id = ctx.pathParamAsClass("id", Long.class).get();
            repository.deleteOperator(id);
            sessions.revokeByOperatorId(id);
            ctx.status(204);
        });
        app.get("/api/incidents", ctx -> {
            requireSession(ctx, null);
            ctx.json(repository.findIncidents());
        });
        app.post("/api/incidents", ctx -> {
            requireSession(ctx, null);
            RecordConflictRequest req = ctx.bodyAsClass(RecordConflictRequest.class);
            ctx.json(repository.recordConflict(req.sourceKey(), req.callsignA(), req.callsignB()));
        });

        app.post("/api/incidents/{id}/acknowledge", ctx -> {
            SessionManager.Session session = requireSession(ctx, null);
            long id = ctx.pathParamAsClass("id", Long.class).get();
            repository.acknowledgeIncident(id, session.username());
            ctx.status(204);
        });



        return app;
    }

    private SessionManager.Session requireSession(Context ctx, String requiredRole) {

        SessionManager.Session session = sessions.findByAuthHeader(ctx.header("Authorization"))
                .orElseThrow(() -> new UnauthorizedResponse("Authentication required."));

        if (requiredRole != null && !session.role().equals(requiredRole)){
            throw new ForbiddenResponse("Insufficient role");
        }
        return session;
    }
}
