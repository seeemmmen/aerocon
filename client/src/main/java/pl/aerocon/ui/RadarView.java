package pl.aerocon.ui;

import javafx.scene.Cursor;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.layout.Region;
import javafx.scene.paint.Color;
import javafx.scene.shape.ArcType;
import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;
import javafx.scene.text.TextAlignment;
import pl.aerocon.api.ConflictSnapshot;
import pl.aerocon.api.FlightSnapshot;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.function.Consumer;

public final class RadarView extends Region {
    private static final Color BACKGROUND = Color.web("#091827");
    private static final Color GRID = Color.web("#112b39");
    private static final Color RING = Color.web("#12434d");
    private static final Color MUTED = Color.web("#71889b");
    private static final Color CYAN = Color.web("#00dbc1");
    private static final Color RED = Color.web("#ed2863");

    private final Canvas canvas = new Canvas();
    private List<FlightSnapshot> flights;
    private List<ConflictSnapshot> conflicts = List.of();
    private final Consumer<FlightSnapshot> onSelect;
    private String selectedCallsign;
    private Consumer<double[]> picker;
    private int range = 15;
    private boolean trajectoryVisible;
    private double sweep = 32;

    public RadarView(List<FlightSnapshot> flights, Consumer<FlightSnapshot> onSelect) {
        this.flights = flights;
        this.onSelect = onSelect;
        getChildren().add(canvas);
        setMinSize(200, 260);
        setPrefSize(720, 640);
        canvas.setOnMouseClicked(event -> {
            if (picker != null) {
                double ppm = pixelsPerNm();
                double xNm = clamp((event.getX() - canvas.getWidth() / 2) / ppm, -18.0, 18.0);
                double zNm = clamp((event.getY() - canvas.getHeight() / 2) / ppm, -18.0, 18.0);
                Consumer<double[]> callback = picker;
                picker = null;
                canvas.setCursor(Cursor.DEFAULT);
                callback.accept(new double[]{xNm, zNm});
            } else {
                FlightSnapshot hit = hitFlight(event.getX(), event.getY());
                if (hit != null) {
                    selectedCallsign = hit.callsign();
                    redraw();
                    onSelect.accept(hit);
                }
            }
        });
        canvas.setOnMouseMoved(event -> canvas.setCursor(picker != null ? Cursor.CROSSHAIR
                : hitFlight(event.getX(), event.getY()) != null ? Cursor.HAND : Cursor.DEFAULT));
    }

    public void updateState(List<FlightSnapshot> flights, List<ConflictSnapshot> conflicts) {
        this.flights = flights == null ? List.of() : flights;
        this.conflicts = conflicts == null ? List.of() : conflicts;
        redraw();
    }

    public void setSelectedCallsign(String callsign) {
        selectedCallsign = callsign;
        redraw();
    }

    public void setRange(int nm) {
        range = Math.max(5, Math.min(60, nm));
        redraw();
    }

    public void setTrajectoryVisible(boolean visible) {
        trajectoryVisible = visible;
        redraw();
    }

    public void setSweep(double degrees) {
        sweep = degrees % 360;
        redraw();
    }

    public void setPicking(Consumer<double[]> picker) {
        this.picker = picker;
        canvas.setCursor(picker == null ? Cursor.DEFAULT : Cursor.CROSSHAIR);
        redraw();
    }

    @Override
    protected void layoutChildren() {
        canvas.setWidth(getWidth());
        canvas.setHeight(getHeight());
        redraw();
    }

    public void redraw() {
        double width = canvas.getWidth();
        double height = canvas.getHeight();
        if (width < 1 || height < 1) return;
        GraphicsContext g = canvas.getGraphicsContext2D();
        g.setGlobalAlpha(1);
        g.setLineDashes();
        g.setFill(BACKGROUND);
        g.fillRect(0, 0, width, height);
        g.save();
        g.beginPath();
        g.rect(0, 0, width, height);
        g.clip();

        drawGrid(g, width, height);
        drawScope(g, width, height);
        drawConflicts(g, width, height);
        for (FlightSnapshot flight : flights) drawFlight(g, flight, width, height);
        drawInstruments(g, width, height);

        if (picker != null) {
            g.setFill(Color.web("#0e2b38", .96));
            double boxWidth = Math.min(360, width - 32);
            g.fillRoundRect((width - boxWidth) / 2, height - 68, boxWidth, 34, 4, 4);
            g.setFont(Font.font("Consolas", 10));
            g.setTextAlign(TextAlignment.CENTER);
            g.setFill(CYAN);
            g.fillText("CLICK ON RADAR TO PLACE NEW FLIGHT", width / 2, height - 47);
        }
        g.restore();
    }

    private void drawGrid(GraphicsContext g, double width, double height) {
        double step = 32;
        double cx = width / 2;
        double cy = height / 2;
        g.setLineWidth(.65);
        g.setStroke(GRID);
        for (double x = cx % step; x < width; x += step) g.strokeLine(x, 0, x, height);
        for (double y = cy % step; y < height; y += step) g.strokeLine(0, y, width, y);
        g.setStroke(Color.web("#153642"));
        g.setLineWidth(.8);
        g.strokeLine(cx, 0, cx, height);
        g.strokeLine(0, cy, width, cy);
    }

    private void drawScope(GraphicsContext g, double width, double height) {
        double cx = width / 2;
        double cy = height / 2;
        double radius = scopeRadius();

        g.setStroke(RING);
        g.setLineWidth(.8);
        for (int i = 1; i <= 4; i++) {
            double r = radius * i / 4;
            g.strokeOval(cx - r, cy - r, r * 2, r * 2);
        }
        g.setStroke(Color.web("#10404a", .65));
        for (int angle = 0; angle < 360; angle += 30) {
            double a = Math.toRadians(angle - 90);
            double r1 = radius - (angle % 90 == 0 ? 9 : 5);
            g.strokeLine(cx + Math.cos(a) * r1, cy + Math.sin(a) * r1,
                    cx + Math.cos(a) * radius, cy + Math.sin(a) * radius);
        }
        double a = Math.toRadians(sweep - 90);
        g.setFill(Color.web("#00dbc1", .018));
        g.fillArc(cx - radius, cy - radius, radius * 2, radius * 2,
                90 - sweep, 20, ArcType.ROUND);
        g.setStroke(Color.web("#00dbc1", .14));
        g.strokeLine(cx, cy, cx + Math.cos(a) * radius, cy + Math.sin(a) * radius);

        g.setFont(Font.font("Consolas", 10));
        g.setFill(Color.web("#00dbc1", .65));
        g.setTextAlign(TextAlignment.CENTER);
        g.fillText("N", cx, Math.max(13, cy - radius - 8));
        g.setFill(Color.web("#547683", .7));
        g.fillText("E", Math.min(width - 9, cx + radius + 12), cy + 3);
        g.fillText("W", Math.max(9, cx - radius - 12), cy + 3);
        g.fillText("S", cx, Math.min(height - 12, cy + radius + 14));
        g.setFill(CYAN);
        g.fillOval(cx - 2.5, cy - 2.5, 5, 5);
        g.setStroke(Color.web("#00dbc1", .55));
        g.strokeLine(cx - 7, cy, cx - 4, cy);
        g.strokeLine(cx + 4, cy, cx + 7, cy);
        g.strokeLine(cx, cy - 7, cx, cy - 4);
        g.strokeLine(cx, cy + 4, cx, cy + 7);
        g.setTextAlign(TextAlignment.LEFT);
    }

    private void drawConflicts(GraphicsContext g, double width, double height) {
        if (conflicts.isEmpty()) return;
        ConflictSnapshot focused = conflicts.stream()
                .filter(c -> Objects.equals(c.callsignA(), selectedCallsign) || Objects.equals(c.callsignB(), selectedCallsign))
                .findFirst()
                .orElse(conflicts.getFirst());

        double focusedX = 0, focusedY = 0;
        for (ConflictSnapshot conflict : conflicts) {
            FlightSnapshot a = findByCallsign(conflict.callsignA());
            FlightSnapshot b = findByCallsign(conflict.callsignB());
            double pairX = screenX(conflict.cpaXNm()), pairY = screenY(conflict.cpaZNm());
            g.setStroke(Color.web("#ed2863", .72));
            g.setLineWidth(1.1);
            g.setLineDashes(5, 5);
            if (a != null) g.strokeLine(screenX(a.xNm()), screenY(a.zNm()), pairX, pairY);
            if (b != null) g.strokeLine(screenX(b.xNm()), screenY(b.zNm()), pairX, pairY);
            g.setLineDashes();
            g.setFill(Color.web("#ed2863", .075));
            g.fillOval(pairX - 21, pairY - 21, 42, 42);
            g.setStroke(Color.web("#ed2863", .4));
            g.strokeOval(pairX - 21, pairY - 21, 42, 42);
            g.strokeLine(pairX - 6, pairY - 6, pairX + 6, pairY + 6);
            g.strokeLine(pairX - 6, pairY + 6, pairX + 6, pairY - 6);
            if (conflict == focused) {
                focusedX = pairX;
                focusedY = pairY;
            }
        }

        double labelWidth = 132;
        double lx = clamp(focusedX + 28, 8, width - labelWidth - 8);
        double ly = clamp(focusedY + 1, 28, height - 58);
        g.setFill(Color.web("#39172e", .86));
        g.fillRoundRect(lx, ly, labelWidth, 42, 3, 3);
        g.setStroke(Color.web("#ed2863", .35));
        g.strokeRoundRect(lx, ly, labelWidth, 42, 3, 3);
        g.setFont(Font.font("Consolas", 10));
        g.setFill(RED);
        int secs = Math.max(0, focused.timeToCpaSec());
        g.fillText(String.format("CPA  /  %02d:%02d", secs / 60, secs % 60), lx + 9, ly + 16);
        g.setFont(Font.font("Consolas", 9));
        g.setFill(Color.web("#d1a0af"));
        g.fillText(String.format(Locale.US, "%.1f NM · %d FT", focused.minHorizontalNm(), focused.minVerticalFt()), lx + 9, ly + 31);
    }

    private void drawFlight(GraphicsContext g, FlightSnapshot flight, double width, double height) {
        double x = screenX(flight.xNm()), y = screenY(flight.zNm());
        if (x < -20 || x > width + 20 || y < -20 || y > height + 20) return;
        Color color = flight.conflict() ? RED : CYAN;
        boolean isSelected = Objects.equals(flight.callsign(), selectedCallsign);
        double heading = Math.toRadians(flight.headingDeg() - 90);
        double dx = Math.cos(heading), dy = Math.sin(heading);

        g.setStroke(flight.conflict() ? Color.web("#ed2863", .32) : Color.web("#00dbc1", .22));
        g.setLineWidth(.8);
        g.setLineDashes(3, 5);
        g.strokeLine(x, y, x + dx * 65, y + dy * 65);
        g.setLineDashes();
        for (int i = 1; i <= 4; i++) {
            g.setFill(color.deriveColor(0, 1, 1, .23 - i * .035));
            g.fillRect(x - dx * i * 11 - 1, y - dy * i * 11 - 1, 2, 2);
        }

        if (isSelected) {
            g.setStroke(color.deriveColor(0, 1, 1, .65));
            g.setLineWidth(.9);
            drawBrackets(g, x, y, 13);
            g.setFill(color.deriveColor(0, 1, 1, .055));
            g.fillRect(x - 13, y - 13, 26, 26);
        }

        if (isSelected && trajectoryVisible) {
            g.setStroke(color.deriveColor(0, 1, 1, .65));
            g.setLineWidth(1);
            g.setLineDashes(7, 6);
            if (flight.destinationInsideRadar() && flight.assignedHeadingDeg() == null) {
                g.strokeLine(x, y, screenX(flight.destXNm()), screenY(flight.destZNm()));
            } else {
                g.strokeLine(x - dx * 140, y - dy * 140, x + dx * 190, y + dy * 190);
            }
            g.setLineDashes();
            for (int i = 1; i <= 3; i++) {
                double tx = x + dx * i * 58, ty = y + dy * i * 58;
                g.strokeOval(tx - 3, ty - 3, 6, 6);
            }
        }

        g.save();
        g.translate(x, y);
        g.rotate(flight.headingDeg());
        g.setStroke(color);
        g.setFill(color.deriveColor(0, 1, 1, .12));
        g.setLineWidth(1.05);
        g.beginPath();
        g.moveTo(0, -8);
        g.lineTo(2, -2);
        g.lineTo(8, 2);
        g.lineTo(8, 4);
        g.lineTo(2, 2);
        g.lineTo(1.6, 6);
        g.lineTo(4, 8);
        g.lineTo(4, 9);
        g.lineTo(0, 7.5);
        g.lineTo(-4, 9);
        g.lineTo(-4, 8);
        g.lineTo(-1.6, 6);
        g.lineTo(-2, 2);
        g.lineTo(-8, 4);
        g.lineTo(-8, 2);
        g.lineTo(-2, -2);
        g.closePath();
        g.fill();
        g.stroke();
        g.restore();

        if (flights.size() > 18 && !isSelected && !flight.conflict()) return;
        double lx = x + 16;
        double ly = y + 17;
        if (lx + 89 > width - 7) lx = x - 92;
        if (ly + 33 > height - 22) ly = y - 36;
        lx = Math.max(7, lx);
        ly = Math.max(20, ly);
        g.setFont(Font.font("Consolas", FontWeight.BOLD, 11));
        g.setFill(color);
        g.fillText(flight.callsign(), lx, ly);
        g.setFont(Font.font("Consolas", 9));
        g.setFill(Color.web("#a6b9c8"));
        g.fillText(String.format(Locale.US, "%,d FT", flight.altitudeFt()), lx, ly + 13);
        g.setFill(MUTED);
        g.fillText(flight.speedKt() + " KT", lx, ly + 25);
    }

    private void drawInstruments(GraphicsContext g, double width, double height) {
        g.setFont(Font.font("Consolas", 9));
        g.setFill(MUTED);
        g.fillText("SSR / ADS-B", 15, 18);
        g.setFill(Color.web("#547383"));
        g.fillText("51°28′ N   000°27′ W", 15, 31);
        g.setTextAlign(TextAlignment.RIGHT);
        g.fillText(String.format("%02d NM", range), width - 14, 18);
        g.fillText("LAST SWEEP  0.5 S", width - 14, height - 14);
        g.setTextAlign(TextAlignment.LEFT);
        g.setStroke(MUTED.deriveColor(0, 1, 1, .7));
        g.setLineWidth(.8);
        double scaleWidth = Math.min(64, width / 7);
        double y = height - 25;
        g.strokeLine(15, y, 15 + scaleWidth, y);
        g.strokeLine(15, y - 3, 15, y + 3);
        g.strokeLine(15 + scaleWidth, y - 3, 15 + scaleWidth, y + 3);
        g.setFill(MUTED);
        g.setFont(Font.font("Consolas", 8));
        g.fillText("0", 14, height - 12);
        g.fillText(Math.max(1, range / 3) + " NM", 15 + scaleWidth - 21, height - 12);
    }

    private void drawBrackets(GraphicsContext g, double x, double y, double r) {
        double l = 5;
        for (int sx : new int[]{-1, 1}) {
            for (int sy : new int[]{-1, 1}) {
                g.strokeLine(x + sx * r, y + sy * r, x + sx * (r - l), y + sy * r);
                g.strokeLine(x + sx * r, y + sy * r, x + sx * r, y + sy * (r - l));
            }
        }
    }

    private FlightSnapshot hitFlight(double x, double y) {
        FlightSnapshot nearest = null;
        double nearestDistance = 20;
        for (FlightSnapshot flight : flights) {
            double distance = Math.hypot(screenX(flight.xNm()) - x, screenY(flight.zNm()) - y);
            if (distance < nearestDistance) {
                nearest = flight;
                nearestDistance = distance;
            }
        }
        return nearest;
    }

    private FlightSnapshot findByCallsign(String callsign) {
        for (FlightSnapshot flight : flights) {
            if (Objects.equals(flight.callsign(), callsign)) return flight;
        }
        return null;
    }

    private double scopeRadius() {
        return Math.max(1, Math.min(canvas.getWidth(), canvas.getHeight()) * .46);
    }

    private double pixelsPerNm() {
        return scopeRadius() / range;
    }

    private double screenX(double xNm) {
        return canvas.getWidth() / 2 + xNm * pixelsPerNm();
    }

    private double screenY(double zNm) {
        return canvas.getHeight() / 2 + zNm * pixelsPerNm();
    }

    private static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }
}
