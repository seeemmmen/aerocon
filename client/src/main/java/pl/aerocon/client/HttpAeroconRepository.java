package pl.aerocon.client;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.*;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

import pl.aerocon.api.*;
import pl.aerocon.data.AeroconRepository;
import pl.aerocon.data.DataAccessException;
import pl.aerocon.model.Incident;
import pl.aerocon.model.Operator;


public final class HttpAeroconRepository implements AeroconRepository {
    private final String baseUrl;
    private final HttpClient http;
    private final ObjectMapper mapper;
    private volatile String authToken;

    public HttpAeroconRepository(String baseUrl) {
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        this.mapper = new ObjectMapper().registerModule(new JavaTimeModule());
    }

    @Override
    public void initialize()  {

        HttpResponse<String> response = send("GET", "/api/health", null);
        if (response.statusCode() != 200) {
            throw new DataAccessException("Aerocon server is unavailable (HTTP " + response.statusCode() + ").");
        }
    }

    @Override
    public Optional<Operator> authenticate(String login, char[] password, String role) {
        HttpResponse<String> response = send("POST", "/api/auth/login", new LoginRequest(login, password == null ? "" : new String(password), role));
        if (response.statusCode() == 401){
            return Optional.empty();
        }
        if (response.statusCode() != 200){
            throw new DataAccessException("Login failed (HTTP " + response.statusCode() + ").");
        }
        pl.aerocon.api.LoginResponse parse = readJson(response.body(),LoginResponse.class);
        this.authToken = parse.token();
        return Optional.of(parse.operator());
    }

    @Override
    public List<Operator> findOperators() {
        HttpResponse<String> response = send("GET", "/api/operators", null);
        ensureSuccess(response);
        List<Operator> lista = readJson(response.body(), new TypeReference<List<Operator>>() {});
        return lista;
    }

    @Override
    public Operator createOperator(String name, String username, String email, String role, boolean enabled,
                                   String clearance, char[] password) {
        CreateOperatorRequest req = new CreateOperatorRequest(
                name, username, email, role, enabled, clearance,
                password == null ? "" : new String(password)
        );
        HttpResponse<String> response = send("POST", "/api/operators",req);
        ensureSuccess(response);
        return readJson(response.body(), Operator.class);
    }

    @Override
    public Operator updateOperator(long id, String name, String username, String email, String role,
                                   boolean enabled, String clearance, char[] newPassword) {
        String password = newPassword == null ? "" : new String(newPassword);
        UpdateOperatorRequest req = new UpdateOperatorRequest(name, username, email, role, enabled, clearance, password);
        HttpResponse<String> response = send("PUT", "/api/operators/" + id, req);
        ensureSuccess(response);
        return readJson(response.body(), Operator.class);
    }

    @Override
    public void deleteOperator(long id) {
        HttpResponse<String> response = send("DELETE", "/api/operators/" + id, null);
        ensureSuccess(response);
    }

    @Override
    public List<Incident> findIncidents() {
        HttpResponse<String> response = send("GET", "/api/incidents", null);
        ensureSuccess(response);
        List<Incident> lista = readJson(response.body(), new TypeReference<List<Incident>>() {});
        return lista;
    }

    @Override
    public Incident recordConflict(String sourceKey, String callsignA, String callsignB) {
        RecordConflictRequest req = new RecordConflictRequest(sourceKey, callsignA, callsignB);
        HttpResponse<String> response = send("POST", "/api/incidents", req);
        ensureSuccess(response);
        return readJson(response.body(), Incident.class);
    }

    @Override
    public void acknowledgeIncident(long id, String actorUsername) {
        HttpResponse<String> response = send("POST", "/api/incidents/" + id + "/acknowledge", null);
        ensureSuccess(response);
    }
    public SimulationSnapshot fetchSimulationState(){
        HttpResponse<String> response = send("GET", "/api/simulation/state", null);
        ensureSuccess(response);
        SimulationSnapshot snap = readJson(response.body(), SimulationSnapshot.class);
        return snap;
    }

    public SimulationSnapshot controlSimulation(SimulationControlRequest request){
        HttpResponse<String> response = send("POST", "/api/simulation/control", request);
        ensureSuccess(response);
        return readJson(response.body(), SimulationSnapshot.class);
    }

    public SimulationSnapshot addFlight(AddFlightRequest request){
        HttpResponse<String> response = send("POST", "/api/simulation/flights", request);
        ensureSuccess(response);
        return readJson(response.body(), SimulationSnapshot.class);
    }

    public SimulationSnapshot generateTraffic(GenerateTrafficRequest request){
        HttpResponse<String> response = send("POST", "/api/simulation/generate", request);
        ensureSuccess(response);
        return readJson(response.body(), SimulationSnapshot.class);
    }

    public SimulationSnapshot assignVector(String callsign, Integer headingDeg){
        HttpResponse<String> response = send("POST", "/api/simulation/flights/" + callsign + "/vector", new AssignVectorRequest(headingDeg));
        ensureSuccess(response);
        return readJson(response.body(), SimulationSnapshot.class);
    }
    public void logout(){
        try {
            if (authToken != null) {
                HttpResponse<String> response = send("POST", "/api/auth/logout", null);
                ensureSuccess(response);
            }
        } finally {
            this.authToken = null;
        }
    }

    private URI uri(String path) {
        return URI.create(baseUrl + path);
    }
    private HttpResponse<String> send(String method, String path, Object body){
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri(path)).timeout(Duration.ofSeconds(10));
        if (authToken != null){
            builder.header("Authorization", "Bearer " + authToken);
        }
            if (body != null) {
                try {
                    String json = mapper.writeValueAsString(body);
                    builder.header("Content-Type", "application/json").method(method, HttpRequest.BodyPublishers.ofString(json));
                } catch (JsonProcessingException e) {
                    throw new RuntimeException(e);
                }
            } else {
                builder.method(method, HttpRequest.BodyPublishers.noBody());
            }
        HttpResponse<String> response = null;
        try {
            response = http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new DataAccessException("Cannot connect to the Aerocon server.", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new DataAccessException("Request to the Aerocon server was interrupted.", e);
        }
        return response;
    }
    private <T> T readJson(String json, Class<T> type) {
        try { return mapper.readValue(json, type); }
        catch (JsonProcessingException ex) { throw new DataAccessException("Invalid server response.", ex); }
    }

    private <T> T readJson(String json, TypeReference<T> type) {
        try { return mapper.readValue(json, type); }
        catch (JsonProcessingException ex) { throw new DataAccessException("Invalid server response.", ex); }
    }
    private void ensureSuccess(HttpResponse<String> response){
        if (response.statusCode() >= 400){
            String message = "Server error (HTTP " + response.statusCode() + ").";
            try {
                ApiError error = mapper.readValue(response.body(), ApiError.class);
                if (error.message() != null && !error.message().isBlank()) message = error.message();
            } catch (JsonProcessingException ignored) { }
            throw new DataAccessException(message);
        }

    }
}
