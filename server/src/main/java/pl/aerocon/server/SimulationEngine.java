package pl.aerocon.server;

import java.util.*;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import pl.aerocon.api.*;
import pl.aerocon.data.AeroconRepository;
import pl.aerocon.data.DataAccessException;
import pl.aerocon.model.Flight;
import pl.aerocon.model.Incident;

public final class SimulationEngine implements AutoCloseable {
    public static final double SECTOR_EXIT_RADIUS_NM = 20.0;
    public static final double APPROACH_RADIUS_NM = 8.0;
    public static final double LANDING_RADIUS_NM = 0.1;
    public static final int LANDING_SPEED_KT = 150;
    public static final double MIN_HORIZONTAL_SEP_NM = 5.0;
    public static final int MIN_VERTICAL_SEP_FT = 1000;
    public static final double CPA_HORIZON_SEC = 180.0;

    private final AeroconRepository repository;
    private final BlackBoxLogger blackBox;
    private final String sessionId;

    private final List<Track> tracks = new ArrayList<>();
    private final Map<String, ActiveConflict> activeConflicts = new HashMap<>();
    private final AtomicReference<SimulationSnapshot> latestSnapshot = new AtomicReference<>();

    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "aerocon-simulation");
        thread.setDaemon(true);
        return thread;
    });

    private boolean running = true;
    private int playbackSpeed = 1;
    private double elapsedSeconds = 18 * 60 + 42;
    private String scenario = "London upper airspace";
    private record CpaMetrics(double tCpa, double dMin, double vMin, double cpaX, double cpaZ, double currentDist){}

    public SimulationEngine(AeroconRepository repository, BlackBoxLogger blackBox) {
        this.repository = repository;
        this.blackBox = blackBox;
        this.sessionId = blackBox.sessionId();
        loadDemoTracks();
        detectConflicts();
        publishSnapshot();
    }

    public void start() {
        scheduler.scheduleAtFixedRate(this::safeTick, 1, 1, TimeUnit.SECONDS);
    }

    public SimulationSnapshot snapshot() {
        return latestSnapshot.get();
    }

    private void safeTick() {
        try {
            tick();
        } catch (Throwable ex) {
            ex.printStackTrace();
        }
    }

    private void loadDemoTracks() {
        tracks.clear();
        tracks.addAll(List.of(
                new Track("BAW452", "British Airways", "A320", "EGLL", "EHAM", 34000, 450, 90, "4521", -10.0, 0.0, false, 20.0, 0.0),
                new Track("AAL217", "American Airlines", "B772", "KJFK", "EGLL", 34000, 430, 0, "2170", 0.0, 9.5, true, 0.0, 0.0),
                new Track("DLH908", "Lufthansa", "A321", "EDDF", "EGLL", 37000, 462, 135, "3452", -9.5, -9.5, true, 0.0, 0.0),
                new Track("UAE031", "Emirates", "A388", "OMDB", "EGLL", 36000, 480, 225, "6214", 9.0, -9.0, true, 0.0, 0.0),
                new Track("AFR168", "Air France", "A320", "LFPG", "EGCC", 32000, 440, 65, "4120", -12.0, 3.0, false, 20.0, -12.0),
                new Track("KLM602", "KLM", "B738", "EHAM", "EGLL", 35000, 455, 315, "5631", 8.5, 8.5, true, 0.0, 0.0),
                new Track("SAS864", "Scandinavian Airlines", "A320", "EKCH", "EGLL", 33000, 425, 30, "2517", -6.0, 10.5, true, 0.0, 0.0),
                new Track("SWR116", "Swiss", "A220", "LSZH", "EGLL", 38000, 470, 270, "1402", 12.0, 0.0, true, 0.0, 0.0)
        ));
    }

    private synchronized void tick() {
        if (!running) return;
        for (int i = 1; i <= playbackSpeed; i++){

            Iterator<Track> it = tracks.iterator();
            while (it.hasNext()) {
                Track t = it.next();
                stepTrack(t, 1.0);

                String callsign = t.callsign;
                if (t.phase.equals("LANDED") || t.phase.equals("EXITED")) {
                    Map<String, Object> info = new HashMap<>();
                    info.put(callsign,t.toSnapshot());
                    blackBox.logEvent(t.phase, info);
                    it.remove();
                }
            }
            elapsedSeconds += 1.0;
            detectConflicts();
            publishSnapshot();
            blackBox.logTick(latestSnapshot.get());
        }
        blackBox.flush();
    }

    private boolean stepTrack(Track track, double dtSec) {
        if (track.assignedHeadingDeg != null){
            if (track.autoResumeOnClear && !track.conflict && canSafelyResume(track)){
                track.assignedHeadingDeg = null;
                track.autoResumeOnClear = false;
                track.headingDeg = nominalHeading(track);
            }
            else{

                track.headingDeg = track.assignedHeadingDeg;
            }

        }
        double rad = Math.toRadians(track.headingDeg);
        double distNm = (track.speedKt / 3600.0) * dtSec;
        track.xNm += Math.sin(rad) * distNm;
        track.zNm -= Math.cos(rad) * distNm;
        if (track.destinationInsideRadar){
            double distToDest = Math.hypot(track.destXNm - track.xNm, track.destZNm - track.zNm);
            if (distToDest <= Math.max(LANDING_RADIUS_NM, distNm)){
                track.phase = "LANDED";
                return false;
            }
            if (distToDest <= APPROACH_RADIUS_NM) {
                track.phase = "APPROACH";
                double secondsLeft = Math.max(1.0, (distToDest / Math.max(1.0, track.speedKt)) * 3600.0);
                track.speedKt = LANDING_SPEED_KT;
                double dropPerSec = track.altitudeFt / secondsLeft;
                track.altitudeFt = Math.max(0.0, track.altitudeFt - dropPerSec * dtSec);
                track.verticalRateFpm = -(int) Math.round(dropPerSec * 60.0);
            }

        }
        if (Math.hypot(track.xNm, track.zNm) > SECTOR_EXIT_RADIUS_NM) {
            track.phase = "EXITED";
            return false;
        }
        if (track.destinationInsideRadar && track.assignedHeadingDeg == null){
            double dx = track.destXNm - track.xNm;
            double dz = track.destZNm - track.zNm;
            double deg = (Math.toDegrees(Math.atan2(dx, -dz)) % 360 + 360) % 360;
            track.headingDeg = deg;
        }

        return true;
    }
    private static CpaMetrics computeCpa(Track a, double headingADeg, Track b, double headingBDeg){
        double rx = b.xNm - a.xNm;
        double rz = b.zNm - a.zNm;
        double vMin = Math.abs(a.altitudeFt - b.altitudeFt);
        double currentDistNm = Math.hypot(rx, rz);
        double radA = Math.toRadians(headingADeg);
        double speedA = a.speedKt / 3600.0;
        double vax = speedA * Math.sin(radA);
        double vaz = -speedA * Math.cos(radA);
        double radB = Math.toRadians(headingBDeg);
        double speedB = b.speedKt/3600.0;
        double vbx = speedB * Math.sin(radB);
        double vbz = speedB * -Math.cos(radB);
        double vx = vbx - vax;
        double vz = vbz - vaz;
        double v2 = vx*vx + vz*vz;
        double v1 = rx * vx + rz * vz;
            double tCpa = v2 < 1e-9 ? 0.0 : Math.clamp(-v1 / v2, 0.0, CPA_HORIZON_SEC);
        double dMin = Math.hypot(rx + vx * tCpa, rz + vz * tCpa);
        double cpaX = (a.xNm + vax * tCpa + b.xNm + vbx * tCpa) / 2.0;;
        double cpaZ = (a.zNm + vaz * tCpa + b.zNm + vbz * tCpa) / 2.0;
        return new CpaMetrics(tCpa, dMin, vMin, cpaX, cpaZ, currentDistNm);

    }
    private void detectConflicts() {
        for (Track t : tracks){
            t.conflict = false;
        }
        Set<String> currentPairs = new HashSet<>();
        Set<String> collidedCallsigns = new HashSet<>();
        for (int i = 0; i < tracks.size(); i++){
            for (int j = i+1; j < tracks.size(); j++){
                Track a = tracks.get(i);
                Track b = tracks.get(j);
                CpaMetrics m = computeCpa(a, a.headingDeg, b, b.headingDeg);
                if (m.currentDist() <= 0.2 && m.vMin() < 300.0){
                    collidedCallsigns.add(a.callsign);
                    collidedCallsigns.add(b.callsign);
                    a.phase = "COLLISION";
                    b.phase  = "COLLISION";
                    double distanceNm = m.currentDist();
                    double verticalFt = (int) Math.round(m.vMin());
                    blackBox.logEvent("COLLISION", Map.of("Plane a:", a.toSnapshot(), "Plane b", b.toSnapshot(), "dist", distanceNm, "vert", verticalFt));
                    continue;
                }
                if (m.dMin < MIN_HORIZONTAL_SEP_NM && m.vMin < MIN_VERTICAL_SEP_FT){
                    a.conflict = true; b.conflict = true;
                    String pairKey = Stream.of(a.callsign, b.callsign).sorted().collect(Collectors.joining("/"));
                    currentPairs.add(pairKey);
                    if (activeConflicts.get(pairKey) == null){
                        String sourceKey = sessionId + "/" + pairKey + "/" + (long) elapsedSeconds;
                        Incident incident = repository.recordConflict(sourceKey, a.callsign, b.callsign);
                        ActiveConflict conflict = new ActiveConflict(incident.id(), sourceKey, a.callsign, b.callsign);
                        activeConflicts.put(pairKey, conflict);
                        blackBox.logEvent("CONFLICT_OPENED", Map.of("pair", pairKey, "incident", incident.id()));
                    }
                    ActiveConflict conflict = activeConflicts.get(pairKey);
                    conflict.timeToCpaSec = (int) Math.round(m.tCpa);
                    conflict.minHorizontalNm = m.dMin;
                    conflict.minVerticalFt = (int) Math.round(m.vMin);
                    conflict.cpaXNm = m.cpaX;
                    conflict.cpaZNm = m.cpaZ;

                }
            }
        }
        if (!collidedCallsigns.isEmpty()) {
            tracks.removeIf(t -> collidedCallsigns.contains(t.callsign));
        }
        var it = activeConflicts.entrySet().iterator();
        while (it.hasNext()){
            var entry = it.next();
            if (!currentPairs.contains(entry.getKey())){
                ActiveConflict conflict = entry.getValue();
                boolean collided = collidedCallsigns.contains(conflict.callsignA) || collidedCallsigns.contains(conflict.callsignB);
                boolean handled = !collided && (conflict.acknowledged || conflict.vectored);
                if (handled) {
                    repository.resolveIncident(conflict.incidentId);
                    blackBox.logEvent("CONFLICT_RESOLVED", Map.of("pair", entry.getKey(), "incident", conflict.incidentId));
                } else {
                    blackBox.logEvent("CONFLICT_UNHANDLED", Map.of("pair", entry.getKey(), "incident", conflict.incidentId));
                }
                it.remove();
            }
        }

    }
    private static double nominalHeading(Track track){
        if (!track.destinationInsideRadar){
            return track.baseHeadingDeg;

        }
        double dx = track.destXNm - track.xNm;
        double dz = track.destZNm - track.zNm;
        return (Math.toDegrees(Math.atan2(dx, -dz)) % 360.0 + 360.0) % 360.0;
    }
    private boolean canSafelyResume(Track track){
        double candidateHeading = nominalHeading(track);
        for (Track other : tracks){
            if (other == track){
                continue;
            }
            CpaMetrics m = computeCpa(track, candidateHeading, other, other.headingDeg);
            double min = MIN_HORIZONTAL_SEP_NM + 0.5;
            if (m.vMin() < MIN_VERTICAL_SEP_FT && (m.dMin() < min || m.currentDist() < min)){
                return false;
            }
        }
        return true;
    }
    public synchronized SimulationSnapshot control(SimulationControlRequest request, String actorUsername) {
        if (request.running() != null){
            this.running = request.running();
        }
        if (request.playbackSpeed() != null){
            if (request.playbackSpeed() == 1 || request.playbackSpeed() == 2 || request.playbackSpeed() == 4 || request.playbackSpeed() == 8){
                this.playbackSpeed = request.playbackSpeed();
            }
            else
            {
                throw new DataAccessException("Unsupported mode");
            }
        }
        blackBox.logEvent("COMMAND", Map.of("running", this.running, "speed", this.playbackSpeed, "actor", actorUsername));

        publishSnapshot();
        return latestSnapshot.get();
    }

    public synchronized SimulationSnapshot addFlight(AddFlightRequest request, String actorUsername) {
        if (request.callsign() == null || request.callsign().isBlank()) {
            throw new DataAccessException("Callsign is required.");
        }
        String callsign = request.callsign().strip().toUpperCase(java.util.Locale.ROOT);
        for (Track t : tracks) {
            if (t.callsign.equalsIgnoreCase(callsign)) {
                throw new DataAccessException("This callsign is already being tracked.");
            }
        }
        Track track = new Track(callsign, request.airline(), request.type(), request.origin(), request.destination(),
                request.altitudeFt(), request.speedKt(), request.headingDeg(), request.squawk(),
                request.xNm(), request.zNm(), request.destinationInsideRadar(), request.destXNm(), request.destZNm());
        tracks.add(track);
        detectConflicts();
        blackBox.logEvent("COMMAND", Map.of("action", "ADD_FLIGHT", "actor", actorUsername, "flight", track.toSnapshot()));
        publishSnapshot();
        return latestSnapshot.get();
    }

    public synchronized SimulationSnapshot generateTraffic(GenerateTrafficRequest request, String actorUsername) {
        int n = request.count();
        if (n < 1 || n > 50) {
            throw new DataAccessException("Number of aircraft must be between 1 and 50.");
        }
        if (request.injectConflict() && n < 2) {
            throw new DataAccessException("At least two aircraft are needed for a conflict scenario.");
        }
        if (request.clearExisting()) {
            tracks.clear();
            activeConflicts.clear();
        }
        java.util.Random random = new java.util.Random();
        Set<String> used = new HashSet<>();
        tracks.forEach(t -> used.add(t.callsign));
        String[] prefixes = request.commercial()
                ? new String[]{"BAW", "LOT", "DLH", "KLM", "AFR", "FDX", "SAS", "UAE"}
                : new String[]{"TST"};
        for (int i = 0; i < n; i++) {
            String callsign;
            do {
                callsign = prefixes[random.nextInt(prefixes.length)] + (100 + random.nextInt(8900));
            } while (!used.add(callsign));
            boolean danger = request.injectConflict() && i < 2;
            double xNm = -13.0 + random.nextDouble() * 26.0;
            double zNm = -13.0 + random.nextDouble() * 26.0;
            int hdg = random.nextInt(360);
            int altitude = request.randomizeAltitudes() ? (28 + random.nextInt(12)) * 1000 : 34000;
            int speed = 420 + random.nextInt(70);
            boolean inside = random.nextBoolean();
            if (danger) {
                xNm = i == 0 ? -10.0 : 0.0;
                zNm = i == 0 ? 0.0 : 9.5;
                hdg = i == 0 ? 90 : 0;
                altitude = 34000;
                speed = i == 0 ? 450 : 430;
                inside = i == 1;
            }
            double destX = inside ? 0.0 : 20.0;
            double destZ = 0.0;
            tracks.add(new Track(
                    callsign,
                    request.commercial() ? "Synthetic commercial traffic" : "Training flight",
                    "A320",
                    "EGLL",
                    inside ? "EGLL" : "EHAM",
                    altitude,
                    speed,
                    hdg,
                    String.format("%04o", random.nextInt(4096)),
                    xNm,
                    zNm,
                    inside,
                    destX,
                    destZ
            ));
        }
        if (request.scenario() != null && !request.scenario().isBlank()) {
            this.scenario = request.scenario().strip();
        }
        detectConflicts();
        blackBox.logEvent("COMMAND", Map.of(
                "action", "GENERATE_TRAFFIC",
                "actor", actorUsername,
                "count", n,
                "scenario", this.scenario
        ));
        publishSnapshot();
        return latestSnapshot.get();
    }

    public synchronized SimulationSnapshot assignVector(String callsign, Integer headingDeg, String actorUsername) {
        if (headingDeg != null && (headingDeg < 0 || headingDeg > 359)) {
            throw new DataAccessException("Heading must be between 0 and 359 degrees.");
        }

        Track target = null;
        for (Track t : tracks){
            if (t.callsign.equalsIgnoreCase(callsign)){
                target = t;


            }
        }
        if (target == null){
            throw new DataAccessException("Flight not found: " + callsign);
        }
        if (headingDeg == null){
            target.assignedHeadingDeg = null;
            target.autoResumeOnClear = false;
            target.headingDeg = nominalHeading(target);
        }
        else{
            boolean avoiding = target.conflict || !canSafelyResume(target);
            target.autoResumeOnClear = target.autoResumeOnClear || avoiding;;
            for (ActiveConflict c : activeConflicts.values()) {
                if (c.callsignA.equals(target.callsign) || c.callsignB.equals(target.callsign)){
                    c.vectored = true;
                }
            }
            target.assignedHeadingDeg = headingDeg;
            target.headingDeg = headingDeg;
        }
        detectConflicts();
        blackBox.logEvent("COMMAND", Map.of(
                "callsign", callsign, "new vector",headingDeg == null ? "CLEAR" : headingDeg, "actor", actorUsername
        ));
        publishSnapshot();
        return latestSnapshot.get();
    }

    public synchronized void markIncidentAcknowledged(long incidentId) {
        for (ActiveConflict conflict : activeConflicts.values()) {
            if (conflict.incidentId == incidentId) {
                conflict.acknowledged = true;
            }
        }
        publishSnapshot();
    }

    private void publishSnapshot() {
        List<FlightSnapshot> flightSnapshots = tracks.stream().map(Track::toSnapshot).toList();
        List<ConflictSnapshot> conflictSnapshots = activeConflicts.values().stream()
                .map(ActiveConflict::toSnapshot)
                .toList();
        latestSnapshot.set(new SimulationSnapshot(
                sessionId, running, playbackSpeed, elapsedSeconds, scenario, flightSnapshots, conflictSnapshots
        ));
    }

    @Override
    public void close() {
        scheduler.shutdownNow();
        blackBox.close();
    }

    static final class Track {
        final String callsign, airline, type, origin, destination, squawk;
        double xNm, zNm;
        double altitudeFt;
        double speedKt;
        double headingDeg;
        int verticalRateFpm;
        final boolean destinationInsideRadar;
        final double destXNm, destZNm;
        Integer assignedHeadingDeg;
        String phase = "CRUISE";
        boolean conflict;
        boolean autoResumeOnClear;
        double baseHeadingDeg;

        Track(String callsign, String airline, String type, String origin, String destination,
              int altitudeFt, int speedKt, int headingDeg, String squawk,
              double xNm, double zNm, boolean destinationInsideRadar, double destXNm, double destZNm) {
            this.callsign = callsign;
            this.airline = airline;
            this.type = type;
            this.origin = origin;
            this.destination = destination;
            this.altitudeFt = altitudeFt;
            this.speedKt = speedKt;
            this.headingDeg = headingDeg;
            this.squawk = squawk;
            this.xNm = xNm;
            this.zNm = zNm;
            this.destinationInsideRadar = destinationInsideRadar;
            this.destXNm = destXNm;
            this.destZNm = destZNm;
            this.baseHeadingDeg = headingDeg;
        }

        FlightSnapshot toSnapshot() {
            return new FlightSnapshot(
                    callsign, airline, type, origin, destination, squawk,
                    xNm, zNm, (int) Math.round(altitudeFt), (int) Math.round(speedKt),
                    ((int) Math.round(headingDeg) % 360 + 360) % 360,
                    verticalRateFpm, destinationInsideRadar, destXNm, destZNm,
                    assignedHeadingDeg, phase, conflict
            );
        }
    }

    static final class ActiveConflict {
        final long incidentId;
        final String sourceKey;
        final String callsignA;
        final String callsignB;
        int timeToCpaSec;
        double minHorizontalNm;
        int minVerticalFt;
        double cpaXNm;
        double cpaZNm;
        boolean acknowledged;
        boolean vectored;


        ActiveConflict(long incidentId, String sourceKey, String callsignA, String callsignB) {
            this.incidentId = incidentId;
            this.sourceKey = sourceKey;
            this.callsignA = callsignA;
            this.callsignB = callsignB;
        }

        ConflictSnapshot toSnapshot() {
            return new ConflictSnapshot(
                    incidentId, callsignA, callsignB,
                    timeToCpaSec, minHorizontalNm, minVerticalFt, cpaXNm, cpaZNm, acknowledged
            );
        }
    }

    static String newSessionId() {
        return UUID.randomUUID().toString().substring(0, 8);
    }
}
