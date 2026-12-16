package pl.aerocon;

import java.awt.image.BufferedImage;
import java.io.File;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.imageio.ImageIO;
import javafx.animation.KeyFrame;
import javafx.animation.PauseTransition;
import javafx.animation.Timeline;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.geometry.Rectangle2D;
import javafx.scene.Scene;
import javafx.scene.SnapshotParameters;
import javafx.scene.control.*;
import javafx.scene.image.WritableImage;
import javafx.scene.layout.*;
import javafx.stage.Screen;
import javafx.stage.Stage;
import javafx.util.Duration;
import pl.aerocon.api.ConflictSnapshot;
import pl.aerocon.api.FlightSnapshot;
import pl.aerocon.api.SimulationControlRequest;
import pl.aerocon.api.SimulationSnapshot;
import pl.aerocon.client.HttpAeroconRepository;
import pl.aerocon.model.Operator;
import pl.aerocon.ui.AdminView;
import pl.aerocon.ui.RadarView;
import pl.aerocon.ui.SimulationDialogs;
import static pl.aerocon.ui.Ui.*;

public final class AeroconApplication extends Application {
    private List<FlightSnapshot> flights = List.of();
    private List<ConflictSnapshot> conflicts = List.of();
    private final BorderPane shell = new BorderPane();
    private final StackPane root = new StackPane(shell);
    private Stage stage;
    private Timeline clock;
    private RadarView radar;
    private VBox flightRows, details, warnings;
    private Label elapsedLabel, flightCount, trackCount, alertCount, utcClock, statusLabel, scenarioLabel;
    private Button pauseButton;
    private ComboBox<String> speedCombo;
    private boolean updatingControls;
    private String selectedCallsign;
    private String vectorFieldCallsign;
    private TextField vectorInput;
    private boolean running = true, loggedIn, administrator, trajectory;
    private double elapsed = 18 * 60 + 42, sweep;
    private int playback = 1, range = 15;
    private String username = "Maya Chen", scenario = "London upper airspace";
    private AdminView adminView;
    private HttpAeroconRepository repository;
    private Operator currentUser;
    private boolean serverReady, stopping, pollingInFlight;
    private Button loginButton, retryDatabase;
    private Label databaseStatus;
    private final ExecutorService databaseWorker = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "aerocon-http"); thread.setDaemon(true); return thread;
    });
    private final Set<Long> acknowledgingIncidents = new HashSet<>();

    public static void main(String[] args) { launch(args); }

    @Override public void start(Stage stage) {
        this.stage = stage;
        Scene scene = new Scene(root, 1440, 900);
        scene.getStylesheets().add(getClass().getResource("/pl/aerocon/aerocon.css").toExternalForm());
        stage.setTitle("Aerocon — Air Traffic Control / Training");
        stage.setScene(scene); stage.setMinWidth(1120); stage.setMinHeight(740);
        Rectangle2D bounds = Screen.getPrimary().getVisualBounds();
        stage.setWidth(Math.min(1440, bounds.getWidth() - 60));
        stage.setHeight(Math.min(940, bounds.getHeight() - 60));
        shell.setBottom(footer());
        Map<String, String> parameters = getParameters() == null ? Map.of() : getParameters().getNamed();
        if (parameters.containsKey("width")) stage.setWidth(Double.parseDouble(parameters.get("width")));
        if (parameters.containsKey("height")) stage.setHeight(Double.parseDouble(parameters.get("height")));
        showLogin();
        initializeServer();
        clock = new Timeline(new KeyFrame(Duration.millis(500), e -> pollTick()));
        clock.setCycleCount(Timeline.INDEFINITE); clock.play();
        stage.show(); stage.centerOnScreen();
        root.setFocusTraversable(true); root.requestFocus();
        String screenshot = parameters.get("snapshot");
        if (screenshot != null) {
            PauseTransition wait = new PauseTransition(Duration.millis(700));
            wait.setOnFinished(e -> { saveScreenshot(screenshot); Platform.exit(); }); wait.play();
        }
    }

    @Override public void stop() {
        stopping = true;
        if (clock != null) clock.stop();
        if (adminView != null) adminView.shutdown();
        databaseWorker.shutdownNow();
        if (repository != null) repository.close();
    }

    private void initializeServer() {
        serverReady = false; loginButton.setDisable(true);
        databaseStatus.setText("Connecting to server…"); retryDatabase.setVisible(false); retryDatabase.setManaged(false);
        databaseTask(() -> {
            String serverUrl = System.getProperty("aerocon.server.url",
                    System.getenv().getOrDefault("AEROCON_SERVER_URL", "http://127.0.0.1:7070"));
            HttpAeroconRepository connected = new HttpAeroconRepository(serverUrl);
            connected.initialize(); return connected;
        }, connected -> {
            repository = connected; serverReady = true; loginButton.setDisable(false);
            databaseStatus.setText("● Server connected");
        }, failure -> {
            databaseStatus.setText(failure.getMessage()); retryDatabase.setVisible(true); retryDatabase.setManaged(true);
        });
    }

    private <T> void databaseTask(Supplier<T> work, Consumer<T> success, Consumer<Throwable> failure) {
        CompletableFuture.supplyAsync(work, databaseWorker).whenComplete((value, error) -> Platform.runLater(() -> {
            if (stopping) return;
            if (error == null) success.accept(value);
            else { Throwable cause = error instanceof CompletionException && error.getCause() != null ? error.getCause() : error; failure.accept(cause); }
        }));
    }

    private HBox header(String workspace) {
        Label mark = text("◎", "brand-mark");
        Label brand = text("aerocon", "brand");
        HBox header = row(12, mark, brand);
        header.getStyleClass().add("header"); header.setPadding(new Insets(16, 26, 16, 26));
        if (loggedIn) header.getChildren().addAll(text(" / ", "muted"), text(workspace, "muted", "tiny"));
        header.getChildren().add(spacer());
        if (!loggedIn) header.getChildren().add(text("SECURE ACCESS GATEWAY", "eyebrow"));
        header.getChildren().add(text("● SYSTEM ONLINE", "badge"));
        if (loggedIn) {
            alertCount = text("0 ACTIVE ALERTS", "badge");
            if (!administrator) header.getChildren().add(alertCount);
            utcClock = text(utc(), "eyebrow");
            String initials = Arrays.stream(username.strip().split("\\s+")).limit(2).map(part -> part.substring(0, 1)).reduce("", String::concat).toUpperCase(Locale.ROOT);
            header.getChildren().addAll(utcClock, text(initials, "avatar"));
            MenuButton user = new MenuButton(username + "  ⌄"); user.getStyleClass().add("user-menu");
            MenuItem signOut = new MenuItem("Log out"); signOut.setOnAction(e -> logoutAndShowLogin());
            if (administrator) {
                MenuItem admin = new MenuItem("Administration"); admin.setOnAction(e -> showAdmin()); user.getItems().add(admin);
            }
            user.getItems().add(signOut);
            VBox account = new VBox(0, user, text(administrator ? "ADMINISTRATOR" : "CONTROLLER", "eyebrow"));
            header.getChildren().add(account);
        }
        return header;
    }

    private void logoutAndShowLogin() {
        HttpAeroconRepository activeRepo = repository;
        showLogin();
        if (activeRepo != null) {
            databaseTask(() -> { activeRepo.logout(); return true; }, ignored -> {}, ignored -> {});
        }
    }

    private HBox footer() {
        HBox footer = row(16, text("AEROCON / ATC SIMULATION"), text("·"), text("BUILD 0.2.0"), spacer(),
            text("TRAINING ENVIRONMENT"), text("·"), text("NOT FOR OPERATIONAL USE"));
        footer.setPadding(new Insets(10, 24, 10, 24)); footer.getStyleClass().add("footer"); return footer;
    }

    private void showLogin() {
        currentUser = null;
        if (adminView != null) { adminView.shutdown(); adminView = null; }
        loggedIn = false; radar = null; flightRows = null; warnings = null; details = null;
        vectorFieldCallsign = null; vectorInput = null;
        shell.setTop(header(""));
        Label hero = text("Clarity in every\ncontrolled airspace.", "hero-title");
        Label copy = text("Monitor movement. Anticipate conflict. Maintain separation.\nOne coordinated view of the airspace.", "hero-copy");
        List<FlightSnapshot> preview = List.of(new FlightSnapshot(
                "AEROCON / SECTOR 07", "", "", "", "", "", -1.5, -1.0, 34000, 450, 65, 0, false, 20, 0, null, "CRUISE", false
        ));
        RadarView previewRadar = new RadarView(preview, f -> {}); previewRadar.setMinHeight(230); previewRadar.setPrefHeight(340);
        previewRadar.setSelectedCallsign(preview.getFirst().callsign()); previewRadar.setTrajectoryVisible(true);
        VBox.setVgrow(previewRadar, Priority.ALWAYS);
        HBox features = row(22, text("◎  Live surveillance", "muted", "tiny"), text("⌁  Conflict detection", "muted", "tiny"), text("◇  Role-based access", "muted", "tiny"));
        VBox left = new VBox(22, text("—  AIR TRAFFIC CONTROL / SIMULATION SUITE", "eyebrow", "accent"), hero, copy, previewRadar, features);
        left.getStyleClass().add("login-left"); left.setPadding(new Insets(52, 48, 58, 48));
        left.setAlignment(Pos.CENTER_LEFT); left.setMaxHeight(780);
        TextField login = input("maya.chen", "Username"); login.setId("username-field");
        PasswordField password = new PasswordField(); password.setText("aerocon"); password.setId("password-field");
        TextField visiblePassword = input("", "Password"); visiblePassword.textProperty().bindBidirectional(password.textProperty());
        visiblePassword.setVisible(false); visiblePassword.setManaged(false);
        StackPane passwordStack = new StackPane(password, visiblePassword); HBox.setHgrow(passwordStack, Priority.ALWAYS);
        Button reveal = button("◉", "icon-button", () -> {
            boolean show = !visiblePassword.isVisible(); visiblePassword.setVisible(show); visiblePassword.setManaged(show);
            password.setVisible(!show); password.setManaged(!show);
        }); reveal.setTooltip(new Tooltip("Show or hide password"));
        ComboBox<String> role = new ComboBox<>(); role.getItems().addAll("Controller", "Admin"); role.setValue("Controller"); role.setId("role-select");
        Label error = text("", "error"); error.setWrapText(true); error.setManaged(false);
        Button submit = new Button("→  Log In"); submit.getStyleClass().add("primary-button");
        loginButton = submit;
        submit.setDisable(!serverReady);
        submit.setOnAction(event -> {
            if (!serverReady) return;
            submit.setDisable(true); submit.setText("Signing in…"); error.setText(""); error.setManaged(false);
            String loginValue = login.getText(), requestedRole = role.getValue();
            char[] secret = password.getText().toCharArray();
            databaseTask(() -> {
                try { return repository.authenticate(loginValue, secret, requestedRole); }
                finally { Arrays.fill(secret, '\0'); }
            }, authenticated -> {
                submit.setDisable(false); submit.setText("→  Log In");
                if (authenticated.isEmpty()) {
                    error.setText("Invalid credentials or role, or account is disabled."); error.setManaged(true); return;
                }
                currentUser = authenticated.get(); administrator = currentUser.role().equals("Admin"); loggedIn = true;
                username = currentUser.name();
                if (administrator) showAdmin(); else showRadar();
            }, failure -> {
                submit.setDisable(false); submit.setText("→  Log In"); error.setText(failure.getMessage()); error.setManaged(true);
            });
        });
        submit.setId("login-button"); submit.setMaxWidth(Double.MAX_VALUE); submit.setDefaultButton(true);
        Label authorized = text("♙  Authorized personnel only. Your account must be\n     enabled for the selected role.", "muted", "tiny");
        databaseStatus = text(serverReady ? "● Server connected" : "Connecting to server…", "muted", "tiny");
        databaseStatus.setWrapText(true); databaseStatus.setId("database-status");
        retryDatabase = button("Retry server connection", "text-button", this::initializeServer);
        retryDatabase.setVisible(false); retryDatabase.setManaged(false);
        VBox form = new VBox(20,
            text("01 / OPERATOR ACCESS", "eyebrow", "accent"),
            text("Log in to Aerocon", "title"),
            text("Enter your assigned credentials to access\nthe air traffic control environment.", "muted"),
            field("Username", login), field("Password", row(4, passwordStack, reveal)), field("Role", role),
            text("Available roles: Controller / Admin", "muted", "tiny"), submit, error, databaseStatus, retryDatabase, new Separator(), authorized,
            text("Initial demo account: maya.chen / aerocon", "eyebrow"),
            text("Need access? Contact your system administrator.", "muted", "tiny"));
        form.setMaxWidth(350); form.setPadding(new Insets(24, 0, 24, 0));
        StackPane right = new StackPane(form); right.setPadding(new Insets(32, 50, 32, 50)); right.getStyleClass().add("login-form");
        GridPane columns = new GridPane();
        ColumnConstraints a = new ColumnConstraints(); a.setPercentWidth(58);
        ColumnConstraints b = new ColumnConstraints(); b.setPercentWidth(42);
        columns.getColumnConstraints().addAll(a, b); columns.add(left, 0, 0); columns.add(right, 1, 0);
        RowConstraints row = new RowConstraints(); row.setVgrow(Priority.ALWAYS); columns.getRowConstraints().add(row);
        columns.setMinHeight(700);
        shell.setCenter(responsiveScroll(columns));
    }

    private void showRadar() {
        shell.setTop(header("Controller workspace"));
        radar = new RadarView(flights, this::selectFlight); radar.setSelectedCallsign(selectedCallsign); radar.setRange(range);
        radar.setTrajectoryVisible(trajectory);
        VBox left = new VBox(16, simulationControls(), trackedFlights(), row(5, text("↔", "accent"), text("SERVER SYNC / 500 MS", "eyebrow")));
        left.setPrefWidth(210); left.setMinWidth(195); left.setMaxWidth(210);
        VBox center = radarPanel(); HBox.setHgrow(center, Priority.ALWAYS);
        warnings = new VBox(0); warnings.getStyleClass().add("panel");
        details = new VBox(15); details.setPadding(new Insets(17)); details.getStyleClass().add("panel");
        VBox rightContent = new VBox(16, warnings, details);
        ScrollPane right = new ScrollPane(rightContent); right.setFitToWidth(true); right.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        right.setMinWidth(285); right.setPrefWidth(300); right.setMaxWidth(300);
        HBox body = new HBox(16, left, center, right); VBox.setVgrow(body, Priority.ALWAYS);
        flightCount = text("", "eyebrow");
        HBox heading = row(18, text("Airspace overview", "title"), text("SECTOR 07   /   LONDON UPPER", "eyebrow"), spacer(), flightCount);
        if (administrator) heading.getChildren().add(button("Administration →", "secondary-button", this::showAdmin));
        VBox workspace = new VBox(22, heading, body); workspace.setPadding(new Insets(24));
        workspace.setMinHeight(680);
        shell.setCenter(responsiveScroll(workspace));
        refreshFlights();
        pollSimulation();
    }

    private ScrollPane responsiveScroll(Region content) {
        ScrollPane scroll = new ScrollPane(content);
        scroll.setFitToWidth(true); scroll.setFitToHeight(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        return scroll;
    }

    private VBox simulationControls() {
        statusLabel = text(running ? "● RUNNING" : "Ⅱ PAUSED", "badge");
        Button add = button("＋  Add Flight", "primary-button", this::openAddFlight); add.setId("add-flight"); add.setMaxWidth(Double.MAX_VALUE);
        Button generate = button("▤  Generate Test Data", "secondary-button", () -> SimulationDialogs.generate(stage, req ->
            databaseTask(() -> repository.generateTraffic(req), snapshot -> {
                applySnapshot(snapshot);
                notice(snapshot.scenario() + " · " + req.count() + " aircraft generated");
            }, failure -> notice(failure.getMessage()))
        )); generate.setId("generate-traffic"); generate.setMaxWidth(Double.MAX_VALUE);
        pauseButton = button(running ? "Ⅱ  Pause" : "▷  Resume", "secondary-button", () ->
            databaseTask(() -> repository.controlSimulation(new SimulationControlRequest(!running, null)),
                    this::applySnapshot, failure -> notice(failure.getMessage()))
        ); pauseButton.setId("pause-simulation"); pauseButton.setMaxWidth(Double.MAX_VALUE);
        speedCombo = new ComboBox<>(); speedCombo.getItems().addAll("1×", "2×", "4×", "8×"); speedCombo.setValue(playback + "×");
        speedCombo.setOnAction(e -> {
            if (updatingControls || speedCombo.getValue() == null) return;
            int selectedSpeed = Integer.parseInt(speedCombo.getValue().substring(0, 1));
            databaseTask(() -> repository.controlSimulation(new SimulationControlRequest(null, selectedSpeed)),
                    this::applySnapshot, failure -> notice(failure.getMessage()));
        });
        speedCombo.setPrefWidth(66); speedCombo.setMinWidth(66); speedCombo.getStyleClass().add("compact-combo");
        elapsedLabel = text(elapsed(), "mono", "tiny");
        scenarioLabel = text(scenario, "field-label"); scenarioLabel.setWrapText(true);
        VBox box = panel(text("SIMULATION CONTROLS", "eyebrow"), statusLabel,
            new VBox(5, text("CURRENT SCENARIO", "eyebrow"), scenarioLabel, text("SIM-007 / TRAINING", "eyebrow")),
            add, generate, pauseButton,
            row(6, text("Playback speed", "muted", "tiny"), spacer(), speedCombo),
            row(6, text("Elapsed", "muted", "tiny"), spacer(), elapsedLabel));
        box.setSpacing(10); box.setPadding(new Insets(15)); return box;
    }

    private VBox trackedFlights() {
        trackCount = text("00", "eyebrow", "accent");
        flightRows = new VBox(3);
        ScrollPane scroll = new ScrollPane(flightRows); scroll.setFitToWidth(true); scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.setMinHeight(120); VBox.setVgrow(scroll, Priority.ALWAYS);
        VBox list = panel(row(8, text("TRACKED FLIGHTS", "eyebrow"), spacer(), trackCount), scroll);
        list.setSpacing(10); list.setMinHeight(180); VBox.setVgrow(list, Priority.ALWAYS); return list;
    }

    private VBox radarPanel() {
        Label rangeLabel = text("RANGE " + range + " NM", "eyebrow");
        Button minus = button("−", "icon-button", () -> { range = Math.min(40, range + 5); radar.setRange(range); rangeLabel.setText("RANGE " + range + " NM"); });
        Button plus = button("＋", "icon-button", () -> { range = Math.max(10, range - 5); radar.setRange(range); rangeLabel.setText("RANGE " + range + " NM"); });
        minus.setTooltip(new Tooltip("Zoom out")); plus.setTooltip(new Tooltip("Zoom in"));
        Button fullscreen = button("⛶", "icon-button", () -> stage.setFullScreen(!stage.isFullScreen())); fullscreen.setTooltip(new Tooltip("Toggle full screen"));
        HBox toolbar = row(8, text("◎", "accent"), text("SECTOR 07 / LONDON UPPER", "eyebrow"), spacer(), text("NORTH UP", "eyebrow", "accent"), rangeLabel, minus, plus, fullscreen);
        toolbar.setPadding(new Insets(10, 12, 10, 12));
        HBox legend = row(16, text("◇ NORMAL TRACK", "eyebrow", "accent"), text("◇ CONFLICT", "eyebrow", "red-text"), text("┄ PROJECTED PATH", "eyebrow"), spacer());
        legend.setPadding(new Insets(14, 14, 14, 14));
        VBox container = new VBox(toolbar, radar, legend); container.getStyleClass().add("panel"); VBox.setVgrow(radar, Priority.ALWAYS);
        container.setMinWidth(380); return container;
    }

    private void applySnapshot(SimulationSnapshot snapshot) {
        if (snapshot == null || !loggedIn) return;
        this.flights = snapshot.flights() == null ? List.of() : snapshot.flights();
        this.conflicts = snapshot.conflicts() == null ? List.of() : snapshot.conflicts();
        this.running = snapshot.running();
        this.playback = snapshot.playbackSpeed();
        this.elapsed = snapshot.elapsedSeconds();
        if (snapshot.scenario() != null) this.scenario = snapshot.scenario();
        if (selectedCallsign == null || flights.stream().noneMatch(f -> f.callsign().equals(selectedCallsign))) {
            selectedCallsign = flights.isEmpty() ? null : flights.getFirst().callsign();
        }
        if (radar != null) {
            radar.setSelectedCallsign(selectedCallsign);
            radar.updateState(flights, conflicts);
        }
        syncControls();
        refreshFlights();
    }

    private void syncControls() {
        if (pauseButton == null) return;
        updatingControls = true;
        try {
            pauseButton.setText(running ? "Ⅱ  Pause" : "▷  Resume");
            statusLabel.setText(running ? "● RUNNING" : "Ⅱ PAUSED");
            String speedText = playback + "×";
            if (!Objects.equals(speedCombo.getValue(), speedText)) speedCombo.setValue(speedText);
            elapsedLabel.setText(elapsed());
            scenarioLabel.setText(scenario);
        } finally {
            updatingControls = false;
        }
    }

    private void refreshFlights() {
        if (flightRows == null || !loggedIn) return;
        flightRows.getChildren().clear();
        for (FlightSnapshot flight : flights) {
            Label callsign = text(flight.callsign(), "mono", "tiny", flight.conflict() ? "red-text" : "");
            HBox item = row(4, callsign, spacer(), text(flight.flightLevel(), "eyebrow")); item.setPadding(new Insets(5, 8, 5, 8));
            item.getStyleClass().add("flight-row"); if (Objects.equals(flight.callsign(), selectedCallsign)) item.getStyleClass().add("selected");
            item.setOnMouseClicked(e -> selectFlight(flight)); flightRows.getChildren().add(item);
        }
        trackCount.setText(String.format("%02d", flights.size()));
        flightCount.setText(String.format("%02d ACTIVE FLIGHTS     %02d CONFLICT PAIRS", flights.size(), conflicts.size()));
        int active = (int) conflicts.stream().filter(c -> !c.acknowledged()).count();
        if (alertCount != null) {
            alertCount.setText(active + " ACTIVE ALERT" + (active == 1 ? "" : "S"));
            alertCount.getStyleClass().remove("red");
            if (active > 0) alertCount.getStyleClass().add("red");
        }
        renderWarnings(); renderDetails();
        if (radar != null) radar.redraw();
    }

    private void acknowledgeConflict(long incidentId) {
        if (currentUser == null || acknowledgingIncidents.contains(incidentId)) return;
        acknowledgingIncidents.add(incidentId); refreshFlights();
        String actor = currentUser.username();
        databaseTask(() -> { repository.acknowledgeIncident(incidentId, actor); return repository.fetchSimulationState(); }, snapshot -> {
            acknowledgingIncidents.remove(incidentId);
            applySnapshot(snapshot);
            if (adminView != null) adminView.refresh();
            notice("Conflict warning acknowledged and saved");
        }, failure -> {
            acknowledgingIncidents.remove(incidentId); refreshFlights(); notice(failure.getMessage());
        });
    }

    private void selectFlight(FlightSnapshot flight) {
        selectedCallsign = flight == null ? null : flight.callsign();
        if (radar != null) radar.setSelectedCallsign(selectedCallsign);
        refreshFlights();
    }

    private FlightSnapshot selectedFlight() {
        if (selectedCallsign == null) return null;
        return flights.stream().filter(f -> f.callsign().equals(selectedCallsign)).findFirst().orElse(null);
    }

    private void renderWarnings() {
        warnings.getChildren().clear();
        HBox title = row(8, text("△", "red-text"), text("Collision warnings", "section-title"), spacer(), text(String.format("%02d", conflicts.size()), "eyebrow", "red-text"));
        title.setPadding(new Insets(16)); warnings.getChildren().add(title);
        if (conflicts.isEmpty()) {
            Label empty = text("No conflict scenarios active.\nAll training tracks are clear.", "muted"); empty.setPadding(new Insets(0, 16, 20, 16)); warnings.getChildren().add(empty); return;
        }
        for (ConflictSnapshot conflict : conflicts) {
            boolean acknowledged = conflict.acknowledged();
            boolean saving = acknowledgingIncidents.contains(conflict.incidentId());
            String action = acknowledged ? "✓  Acknowledged" : saving ? "Saving…" : "Acknowledge →";
            Button ack = button(action, "text-button", () -> acknowledgeConflict(conflict.incidentId()));
            ack.setId("acknowledge-warning"); ack.setDisable(acknowledged || saving);
            int secs = Math.max(0, conflict.timeToCpaSec());
            VBox card = new VBox(12,
                row(4, text("FLIGHT PAIR", "eyebrow"), spacer(), text("TIME TO CPA", "eyebrow")),
                row(8, new VBox(4, text(conflict.callsignA(), "mono"), text(conflict.callsignB(), "mono")), spacer(),
                        text(String.format("%02d:%02d", secs / 60, secs % 60), "warning-time")),
                text(String.format(Locale.US, "Predicted loss of separation\nCPA %.1f NM / %d ft vertical", conflict.minHorizontalNm(), conflict.minVerticalFt()), "tiny"),
                row(4, text(acknowledged ? "● ACKNOWLEDGED" : "● CRITICAL", "eyebrow", acknowledged ? "accent" : "red-text"), spacer(), ack));
            card.getStyleClass().add("warning-card"); if (acknowledged) card.getStyleClass().add("acknowledged"); warnings.getChildren().add(card);
        }
        Label separation = text("MIN SEP  5.0 NM / 1,000 FT", "eyebrow"); separation.setPadding(new Insets(12, 16, 12, 16)); warnings.getChildren().add(separation);
    }

    private void renderDetails() {
        details.getChildren().clear();
        details.getChildren().add(row(6, text("Flight details", "section-title"), spacer(), text("SELECTED", "eyebrow", "accent")));
        FlightSnapshot f = selectedFlight();
        if (f == null) { details.getChildren().add(text("Select an aircraft on the radar.", "muted")); return; }
        HBox identity = row(6, text(f.callsign(), "title", "mono"), spacer());
        if (f.conflict()) identity.getChildren().add(text("● CONFLICT", "badge", "red"));
        else identity.getChildren().add(text(f.phase(), "eyebrow", "accent"));
        HBox route = row(6, text(f.origin(), "mono"), spacer(), text("→", "accent"), spacer(), text(f.destination(), "mono")); route.getStyleClass().add("route");
        GridPane values = new GridPane(); values.setHgap(16); values.setVgap(18);
        for (int i = 0; i < 2; i++) { ColumnConstraints c = new ColumnConstraints(); c.setPercentWidth(50); values.getColumnConstraints().add(c); }
        values.add(detail("Altitude", String.format(Locale.US, "%,d ft", f.altitudeFt())), 0, 0);
        values.add(detail("Groundspeed", f.speedKt() + " kt"), 1, 0);
        values.add(detail("Heading", String.format("%03d°", f.headingDeg())), 0, 1);
        values.add(detail("Vertical rate", String.format(Locale.US, "%,d ft/min", f.verticalRateFpm())), 1, 1);

        if (vectorInput == null || !Objects.equals(vectorFieldCallsign, f.callsign())) {
            vectorInput = input(f.assignedHeadingDeg() == null ? "" : String.valueOf(f.assignedHeadingDeg()), "0–359°");
            vectorInput.setId("vector-heading-field");
            vectorInput.setPrefWidth(82);
            vectorFieldCallsign = f.callsign();
        }
        Button setVector = button("Set", "primary-button", () -> {
            String raw = vectorInput.getText().strip();
            try {
                int hdg = Integer.parseInt(raw);
                databaseTask(() -> repository.assignVector(f.callsign(), hdg), snapshot -> {
                    applySnapshot(snapshot); notice(f.callsign() + " vectored to " + String.format("%03d°", hdg));
                }, failure -> notice(failure.getMessage()));
            } catch (NumberFormatException ex) { notice("Enter a heading from 0 to 359."); }
        });
        Button clearVector = button("Resume", "secondary-button", () ->
            databaseTask(() -> repository.assignVector(f.callsign(), null), snapshot -> {
                vectorInput.clear(); applySnapshot(snapshot); notice(f.callsign() + " resumed own navigation");
            }, failure -> notice(failure.getMessage()))
        );
        clearVector.setDisable(f.assignedHeadingDeg() == null);
        HBox vectorRow = row(6, vectorInput, setVector, clearVector);
        VBox vectorBox = new VBox(6, text("ATC VECTOR (HEADING)", "eyebrow"), vectorRow);

        Button path = button(trajectory ? "⌁  Hide flight trajectory" : "⌁  View flight trajectory", "secondary-button", () -> {
            trajectory = !trajectory; radar.setTrajectoryVisible(trajectory); renderDetails();
        });
        path.setMaxWidth(Double.MAX_VALUE); path.setId("view-trajectory");
        details.getChildren().addAll(identity, text(f.airline() + " / " + f.type(), "muted", "tiny"), route, values,
            row(6, text("Squawk / Flight rules", "muted", "tiny"), spacer(), text(f.squawk() + " / IFR", "mono", "tiny")),
            vectorBox, path);
    }

    private VBox detail(String caption, String value) { return new VBox(7, text(caption, "muted", "tiny"), text(value, "detail-value")); }

    private void openAddFlight() {
        SimulationDialogs.addFlight(stage, flights, req ->
            databaseTask(() -> repository.addFlight(req), snapshot -> {
                selectedCallsign = req.callsign();
                applySnapshot(snapshot);
                notice(req.callsign() + " added to simulation");
            }, failure -> notice(failure.getMessage())),
            picker -> {
                notice("Click a position on the radar for the new aircraft");
                radar.setPicking(picker);
            });
    }

    private void showAdmin() {
        if (currentUser == null || !currentUser.role().equals("Admin")) return;
        radar = null; flightRows = null; warnings = null; details = null;
        shell.setTop(header("Administration"));
        if (adminView == null) adminView = new AdminView(repository, currentUser, this::showRadar, this::notice);
        else adminView.refresh();
        shell.setCenter(adminView);
    }

    private void notice(String message) {
        Label toast = text(message, "toast"); toast.setMouseTransparent(true);
        StackPane.setAlignment(toast, Pos.BOTTOM_CENTER); StackPane.setMargin(toast, new Insets(0, 0, 50, 0));
        root.getChildren().add(toast);
        PauseTransition hide = new PauseTransition(Duration.seconds(4)); hide.setOnFinished(e -> root.getChildren().remove(toast)); hide.play();
    }

    private void pollTick() {
        if (utcClock != null) utcClock.setText(utc());
        if (!loggedIn || radar == null) return;
        if (running) {
            sweep = (sweep + 2.5 * playback) % 360;
            radar.setSweep(sweep);
        }
        pollSimulation();
    }

    private void pollSimulation() {
        if (!loggedIn || !serverReady || repository == null || pollingInFlight) return;
        pollingInFlight = true;
        databaseTask(repository::fetchSimulationState, snapshot -> {
            pollingInFlight = false;
            applySnapshot(snapshot);
        }, failure -> {
            pollingInFlight = false;
        });
    }

    private String elapsed() { int t = (int) elapsed; return String.format("%02d:%02d:%02d", t / 3600, t / 60 % 60, t % 60); }
    private String utc() { return DateTimeFormatter.ofPattern("HH:mm:ss 'UTC'").withZone(ZoneOffset.UTC).format(Instant.now()); }

    private void saveScreenshot(String filename) {
        try {
            root.applyCss(); root.layout();
            WritableImage image = root.snapshot(new SnapshotParameters(), null);
            BufferedImage output = new BufferedImage((int) image.getWidth(), (int) image.getHeight(), BufferedImage.TYPE_INT_ARGB);
            for (int y = 0; y < output.getHeight(); y++) for (int x = 0; x < output.getWidth(); x++) output.setRGB(x, y, image.getPixelReader().getArgb(x, y));
            File file = new File(filename); if (file.getParentFile() != null) file.getParentFile().mkdirs();
            ImageIO.write(output, "png", file);
            System.out.println("Screenshot saved: " + file.getAbsolutePath());
        } catch (Exception ex) { ex.printStackTrace(); throw new IllegalStateException("Could not save screenshot", ex); }
    }
}
