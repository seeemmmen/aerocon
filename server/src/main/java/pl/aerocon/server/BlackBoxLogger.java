package pl.aerocon.server;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import pl.aerocon.api.BlackBoxSessionInfo;
import pl.aerocon.api.SimulationSnapshot;


public final class BlackBoxLogger implements AutoCloseable {
    private final Path logsDirectory;
    private final String sessionId;
    private final ObjectMapper mapper;
    private final BufferedWriter writer;

    public BlackBoxLogger(Path logsDirectory, String sessionId, ObjectMapper mapper) {
        this.logsDirectory = logsDirectory;
        this.sessionId = sessionId;
        this.mapper = mapper;
        try {
            Files.createDirectories(logsDirectory);
            Path file = logsDirectory.resolve("blackbox-" + sessionId + ".jsonl");
            this.writer = Files.newBufferedWriter(
                    file,
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND
            );
        } catch (IOException ex) {
            throw new IllegalStateException("Cannot open black-box log file.", ex);
        }
    }


    public synchronized void logTick(SimulationSnapshot snapshot) {
        try {
            String json = mapper.writeValueAsString(Map.of("ts", Instant.now().toString(), "type", "TICK", "snapshot", snapshot));
            writer.write(json);
            writer.newLine();
        } catch (IOException ex) {
            throw new RuntimeException(ex);
        }
    }
    public synchronized void flush(){
        try{
            writer.flush();
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }
    public synchronized void logEvent(String type, Map<String, Object> details) {
        try {
            String json = mapper.writeValueAsString(Map.of("ts", Instant.now().toString(), "type", type, "details", details == null ? Map.of() : details));
            writer.write(json);
            writer.newLine();
            writer.flush();
        }
        catch (IOException ex){
            throw new RuntimeException(ex);
        }

    }

    public List<BlackBoxSessionInfo> listSessions() {
        try (var stream = Files.list(logsDirectory)){
            List<BlackBoxSessionInfo> lista = new ArrayList<>();
            for (Path file : stream.toList()){
                String name = file.getFileName().toString();
                if (!name.startsWith("blackbox-") || !name.endsWith(".jsonl")){
                    continue;
                }
                String id = name.substring("blackbox-".length(), name.length() - ".jsonl".length());
                lista.add(new BlackBoxSessionInfo(id, Files.size(file), Files.getLastModifiedTime(file).toInstant().toString()));

            }
            return lista;
        } catch (IOException e) {
            throw new RuntimeException(e);
        }

    }

    public Optional<String> readSession(String requestedSessionId) {
        if (requestedSessionId == null || !requestedSessionId.matches("[A-Za-z0-9_-]{1,64}")) return Optional.empty();
        Path file = logsDirectory.resolve("blackbox-" + requestedSessionId + ".jsonl");
        if (!Files.exists(file)) return Optional.empty();
        try{
            return Optional.of(Files.readString(file, StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new RuntimeException(e);
        }

    }

    public String sessionId() {
        return sessionId;
    }

    @Override
    public synchronized void close() {
        try {
            writer.flush();
            writer.close();
        } catch (IOException ignored) { }
    }
}
