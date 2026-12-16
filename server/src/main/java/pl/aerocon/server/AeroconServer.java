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

import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;
import java.util.Optional;

public final class AeroconServer {
    private static final int DEFAULT_PORT = 7070;

    private final AeroconRepository repository;
    private final SessionManager sessions;
    private final SimulationEngine engine;
    private final BlackBoxLogger blackBox;
    public AeroconServer(AeroconRepository repository, SessionManager sessions, SimulationEngine engine, BlackBoxLogger blackBox) {
        this.repository = repository;
        this.sessions = sessions;
        this.engine = engine;
        this.blackBox = blackBox;
    }

    public static void main(String[] args) {
        DatabaseConfig config = DatabaseConfig.load();
        JdbcAeroconRepository repository = new JdbcAeroconRepository(config);
        repository.initialize();
        SessionManager sessions = new SessionManager();
        ObjectMapper mapper = new ObjectMapper()
                .registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        BlackBoxLogger blackBox = new BlackBoxLogger(Path.of("logs"), SimulationEngine.newSessionId(), mapper);
        SimulationEngine engine = new SimulationEngine(repository, blackBox);
        engine.start();
        Runtime.getRuntime().addShutdownHook(new Thread(engine::close));
        AeroconServer server = new AeroconServer(repository, sessions, engine, blackBox);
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
            engine.markIncidentAcknowledged(id);
            ctx.status(204);
        });

        app.get("/api/simulation/state", ctx -> {
            requireSession(ctx, null);
            ctx.json(engine.snapshot());
        });

        app.post("/api/simulation/control", ctx -> {
            SessionManager.Session session = requireSession(ctx, null);
            SimulationControlRequest req = ctx.bodyAsClass(SimulationControlRequest.class);
            ctx.json(engine.control(req, session.username()));
        });

        app.post("/api/simulation/flights", ctx -> {
            SessionManager.Session session = requireSession(ctx, null);
            AddFlightRequest req = ctx.bodyAsClass(AddFlightRequest.class);
            ctx.json(engine.addFlight(req, session.username()));
        });

        app.post("/api/simulation/generate", ctx -> {
            SessionManager.Session session = requireSession(ctx, null);
            GenerateTrafficRequest req = ctx.bodyAsClass(GenerateTrafficRequest.class);
            ctx.json(engine.generateTraffic(req, session.username()));
        });

        app.post("/api/simulation/flights/{callsign}/vector", ctx -> {
            SessionManager.Session session = requireSession(ctx, null);
            String callsign = ctx.pathParam("callsign");
            AssignVectorRequest req = ctx.bodyAsClass(AssignVectorRequest.class);
            ctx.json(engine.assignVector(callsign, req.headingDeg(), session.username()));
        });

        app.get("/api/blackbox/sessions", ctx -> {
            requireSession(ctx, "Admin");
            ctx.json(blackBox.listSessions());
        });

        app.get("/api/blackbox/sessions/{sessionId}", ctx -> {
            requireSession(ctx, "Admin");
            String sessionId = ctx.pathParam("sessionId");
            Optional<String> content = blackBox.readSession(sessionId);
            if (content.isEmpty()) {
                ctx.status(404).json(new ApiError("Black-box session not found."));
                return;
            }
            ctx.contentType("application/x-ndjson").result(content.get());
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
