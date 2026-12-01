package com.smartride.backend.controller;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@Order(-10)
@RequestMapping("/api/v1/tracking")
public class TrackingController implements ApplicationRunner {
    private static final String TRIP = """
            FROM bookings b
            JOIN fleet_vehicle_assignments a ON a.booking_id = b.id AND a.driver_id = b.driver_id
                AND a.vehicle_id = b.vehicle_id AND a.status = 'IN_PROGRESS'
                AND a.trip_started_at IS NOT NULL AND a.trip_finished_at IS NULL
            JOIN users d ON d.id = a.driver_id AND d.is_active = TRUE AND d.approval_status = 'APPROVED'
            JOIN users c ON c.id = b.customer_id
            JOIN vehicles v ON v.id = b.vehicle_id
            LEFT JOIN trip_tracking t ON t.assignment_id = a.id
            WHERE UPPER(b.status) IN ('ACTIVE', 'IN_PROGRESS') AND UPPER(b.booking_type) = 'WITH_DRIVER'
            """;
    private static final String VIEW = """
            SELECT b.id AS booking_id, b.status, b.pickup_location, b.return_location,
                d.full_name AS driver_name, c.full_name AS customer_name, v.title AS vehicle_name,
                v.registration_number, t.latitude, t.longitude, t.accuracy, t.speed, t.heading,
                t.recorded_at, t.received_at, COALESCE(t.sharing, FALSE) AS sharing, 'DRIVER' AS tracking_mode
            """;
    private static final String SELF_DRIVE_ELIGIBLE = """
            UPPER(b.booking_type) = 'WITHOUT_DRIVER' AND UPPER(b.status) IN ('ACTIVE', 'IN_PROGRESS')
                AND b.return_date > LOCALTIMESTAMP
            """;
    private static final String SELF_DRIVE = """
            FROM bookings b
            JOIN users c ON c.id = b.customer_id
            JOIN vehicles v ON v.id = b.vehicle_id
            LEFT JOIN customer_device_tracking t ON t.booking_id = b.id AND t.ended_at IS NULL
            WHERE
            """ + SELF_DRIVE_ELIGIBLE;
    private static final String SELF_DRIVE_VIEW = VIEW.replace("d.full_name AS driver_name", "NULL AS driver_name")
            .replace("'DRIVER' AS tracking_mode", "'CUSTOMER_DEVICE' AS tracking_mode");
    private static final String SCOPE = """
            AND EXISTS (SELECT 1 FROM fleet_manager_vehicle_access s
                JOIN users m ON m.id = s.fleet_manager_id AND m.is_active = TRUE
                WHERE s.vehicle_id = b.vehicle_id AND m.email = ?)
            """;
    private final JdbcTemplate jdbc;
    private final SimpMessagingTemplate messaging;
    private final long minimumInterval;
    private final long retentionHours;

    public TrackingController(JdbcTemplate jdbc, SimpMessagingTemplate messaging,
            @Value("${tracking.minimum-interval-ms:5000}") long minimumInterval,
            @Value("${tracking.retention-hours:24}") long retentionHours) {
        this.jdbc = jdbc;
        this.messaging = messaging;
        this.minimumInterval = Math.max(1000, minimumInterval);
        this.retentionHours = Math.max(1, retentionHours);
    }

    @Override
    public void run(org.springframework.boot.ApplicationArguments args) {
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS trip_tracking (
                    assignment_id BIGINT PRIMARY KEY REFERENCES fleet_vehicle_assignments(id) ON DELETE CASCADE,
                    booking_id BIGINT NOT NULL REFERENCES bookings(id) ON DELETE CASCADE,
                    driver_id BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                    vehicle_id BIGINT NOT NULL REFERENCES vehicles(id) ON DELETE CASCADE,
                    sharing BOOLEAN NOT NULL DEFAULT TRUE,
                    latitude DOUBLE PRECISION, longitude DOUBLE PRECISION, accuracy DOUBLE PRECISION,
                    speed DOUBLE PRECISION, heading DOUBLE PRECISION,
                    recorded_at TIMESTAMP WITH TIME ZONE, received_at TIMESTAMP WITH TIME ZONE,
                    touched_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
                )
                """);
        jdbc.execute("CREATE INDEX IF NOT EXISTS trip_tracking_booking ON trip_tracking(booking_id)");
        jdbc.execute("CREATE INDEX IF NOT EXISTS trip_tracking_recorded ON trip_tracking(recorded_at)");
        jdbc.execute("CREATE INDEX IF NOT EXISTS trip_tracking_retention ON trip_tracking(touched_at)");
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS customer_device_tracking (
                    booking_id BIGINT PRIMARY KEY REFERENCES bookings(id) ON DELETE CASCADE,
                    session_id VARCHAR(36) NOT NULL,
                    sharing BOOLEAN NOT NULL,
                    consent_at TIMESTAMP WITH TIME ZONE NOT NULL,
                    revoked_at TIMESTAMP WITH TIME ZONE,
                    started_at TIMESTAMP WITH TIME ZONE NOT NULL,
                    ended_at TIMESTAMP WITH TIME ZONE,
                    latitude DOUBLE PRECISION, longitude DOUBLE PRECISION, accuracy DOUBLE PRECISION,
                    speed DOUBLE PRECISION, heading DOUBLE PRECISION,
                    recorded_at TIMESTAMP WITH TIME ZONE, received_at TIMESTAMP WITH TIME ZONE,
                    touched_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
                )
                """);
        jdbc.execute("CREATE INDEX IF NOT EXISTS customer_device_tracking_retention ON customer_device_tracking(touched_at)");
    }

    @Scheduled(fixedDelayString = "${tracking.cleanup-interval-ms:3600000}", initialDelay = 60000)
    public void cleanUp() {
        var cutoff = Instant.now().minus(Duration.ofHours(retentionHours)).atOffset(ZoneOffset.UTC);
        jdbc.update("DELETE FROM trip_tracking WHERE touched_at < ?", cutoff);
        jdbc.update("DELETE FROM customer_device_tracking WHERE touched_at < ?", cutoff);
    }

    @Scheduled(fixedDelayString = "${tracking.session-reconcile-ms:15000}", initialDelay = 15000)
    public void endIneligibleCustomerSessions() {
        jdbc.update("""
                UPDATE customer_device_tracking SET sharing = FALSE, ended_at = CURRENT_TIMESTAMP
                WHERE ended_at IS NULL AND NOT EXISTS (
                    SELECT 1 FROM bookings b WHERE b.id = customer_device_tracking.booking_id AND
                """ + SELF_DRIVE_ELIGIBLE + ")");
    }

    @PostMapping("/bookings/{id}/start")
    @Transactional
    public Map<String, Object> start(Authentication auth, @PathVariable long id,
                                     @RequestBody(required = false) Consent consent) {
        if ("CUSTOMER".equals(role(auth))) {
            lockCustomerBooking(auth, id);
            if (consent == null || !Boolean.TRUE.equals(consent.consent())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Explicit location consent is required");
            }
            String sessionId = UUID.randomUUID().toString();
            jdbc.update("""
                    INSERT INTO customer_device_tracking (booking_id, session_id, sharing, consent_at, started_at)
                    VALUES (?, ?, TRUE, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                    ON CONFLICT (booking_id) DO UPDATE SET
                        session_id = EXCLUDED.session_id, sharing = TRUE, consent_at = CURRENT_TIMESTAMP,
                        started_at = CURRENT_TIMESTAMP, revoked_at = NULL, ended_at = NULL,
                        latitude = NULL, longitude = NULL, accuracy = NULL, speed = NULL, heading = NULL,
                        recorded_at = NULL, received_at = NULL, touched_at = CURRENT_TIMESTAMP
                    """, id, sessionId);
            notifyViewers(id, Map.of("sharing", true));
            return Map.of("minimumIntervalMs", minimumInterval, "sessionId", sessionId);
        }
        long assignment = activeAssignment(auth, id);
        jdbc.update("""
                INSERT INTO trip_tracking(assignment_id, booking_id, driver_id, vehicle_id)
                SELECT id, booking_id, driver_id, vehicle_id FROM fleet_vehicle_assignments WHERE id = ?
                ON CONFLICT (assignment_id) DO UPDATE SET sharing = TRUE, touched_at = now()
                """, assignment);
        return Map.of("minimumIntervalMs", minimumInterval);
    }

    @PostMapping("/bookings/{id}/location")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    public void update(Authentication auth, @PathVariable long id, @Valid @RequestBody Position position,
                       @RequestHeader(value = "X-Tracking-Session", required = false) String sessionId) {
        boolean customer = "CUSTOMER".equals(role(auth));
        long key = customer ? lockCustomerBooking(auth, id) : activeAssignment(auth, id);
        String table = customer ? "customer_device_tracking" : "trip_tracking";
        String identifier = customer ? "booking_id" : "assignment_id";
        String session = customer ? " AND session_id = ? AND revoked_at IS NULL AND ended_at IS NULL" : "";
        Object[] keys = customer ? new Object[] { key, sessionId } : new Object[] { key };
        if (jdbc.queryForList("SELECT 1 FROM " + table + " WHERE " + identifier + " = ? AND sharing" + session, keys).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Location sharing is stopped");
        }
        Instant now = Instant.now();
        if (!within(position.latitude(), -90, 90) || !within(position.longitude(), -180, 180)
                || !within(position.accuracy(), 0, Double.MAX_VALUE)
                || position.speed() != null && !within(position.speed(), 0, Double.MAX_VALUE)
                || position.heading() != null && !within(position.heading(), 0, 360)
                || position.timestamp().isBefore(now.minusSeconds(60))
                || position.timestamp().isAfter(now.plusSeconds(10))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid GPS reading");
        }
        int updated = jdbc.update("""
                UPDATE %s SET latitude = ?, longitude = ?, accuracy = ?, speed = ?, heading = ?,
                    recorded_at = ?, received_at = clock_timestamp(), touched_at = clock_timestamp()
                WHERE %s = ? AND sharing
                    AND (recorded_at IS NULL OR recorded_at < ?)
                    AND (received_at IS NULL OR received_at <= clock_timestamp() - (? * interval '1 millisecond'))
                """.formatted(table, identifier), position.latitude(), position.longitude(), position.accuracy(), position.speed(),
                position.heading(), position.timestamp().atOffset(ZoneOffset.UTC), key,
                position.timestamp().atOffset(ZoneOffset.UTC), minimumInterval);
        if (updated > 0) notifyViewers(id, customer ? Map.of("trackingMode", "CUSTOMER_DEVICE") : position);
    }

    @PostMapping("/bookings/{id}/stop")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    public void stop(Authentication auth, @PathVariable long id,
                     @RequestHeader(value = "X-Tracking-Session", required = false) String sessionId) {
        if ("CUSTOMER".equals(role(auth))) {
            lockOwnedBooking(auth, id);
            String query = """
                    UPDATE customer_device_tracking SET sharing = FALSE, revoked_at = CURRENT_TIMESTAMP,
                        ended_at = COALESCE(ended_at, CURRENT_TIMESTAMP), latitude = NULL, longitude = NULL, accuracy = NULL,
                        speed = NULL, heading = NULL, recorded_at = NULL, received_at = NULL,
                        touched_at = CURRENT_TIMESTAMP
                    WHERE booking_id = ? AND revoked_at IS NULL
                    """;
            int updated = sessionId == null ? jdbc.update(query, id)
                    : jdbc.update(query + " AND session_id = ?", id, sessionId);
            if (updated > 0) notifyViewers(id, Map.of("sharing", false));
            return;
        }
        long assignment = activeAssignment(auth, id);
        jdbc.update("UPDATE trip_tracking SET sharing = FALSE, touched_at = now() WHERE assignment_id = ?", assignment);
        notifyViewers(id, Map.of("sharing", false));
    }

    @GetMapping("/bookings/{id}/current")
    public Map<String, Object> current(Authentication auth, @PathVariable long id) {
        String scope = switch (role(auth)) {
            case "CUSTOMER" -> " AND c.email = ?";
            case "FLEET_MANAGER" -> SCOPE;
            case "ADMIN" -> "";
            default -> throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        };
        Object[] parameters = scope.isEmpty() ? new Object[] { id, id } : new Object[] { id, auth.getName(), id, auth.getName() };
        String filter = " AND b.id = ? " + scope;
        return jdbc.queryForList(VIEW + TRIP + filter + " UNION ALL " + SELF_DRIVE_VIEW + SELF_DRIVE + filter, parameters)
                .stream().findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    @GetMapping("/fleet/active")
    public List<Map<String, Object>> fleet(Authentication auth) {
        if (!"FLEET_MANAGER".equals(role(auth))) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        return jdbc.queryForList(VIEW + TRIP + SCOPE + " UNION ALL " + SELF_DRIVE_VIEW + SELF_DRIVE + SCOPE
                + " ORDER BY booking_id DESC", auth.getName(), auth.getName());
    }

    private long lockCustomerBooking(Authentication auth, long id) {
        lockOwnedBooking(auth, id);
        return jdbc.queryForList("SELECT b.id FROM bookings b WHERE b.id = ? AND " + SELF_DRIVE_ELIGIBLE,
                Long.class, id).stream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    private void lockOwnedBooking(Authentication auth, long id) {
        if (jdbc.queryForList("""
                SELECT b.id FROM bookings b JOIN users c ON c.id = b.customer_id
                WHERE b.id = ? AND c.email = ? AND UPPER(b.booking_type) = 'WITHOUT_DRIVER' FOR UPDATE OF b
                """, Long.class, id, auth.getName()).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
    }

    private long activeAssignment(Authentication auth, long id) {
        if (!"DRIVER".equals(role(auth))) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        var assigned = jdbc.queryForList("SELECT a.id " + TRIP + " AND b.id = ? AND d.email = ? FOR UPDATE OF b, a",
                Long.class, id, auth.getName());
        return assigned.stream().findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    private void notifyViewers(long id, Object event) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                messaging.convertAndSend("/topic/tracking/" + id, event);
            }
        });
    }

    private static String role(Authentication auth) {
        return auth.getAuthorities().stream().map(authority -> authority.getAuthority())
                .filter(value -> value.startsWith("ROLE_")).map(value -> value.substring(5))
                .findFirst().orElse("");
    }

    private static boolean within(double value, double minimum, double maximum) {
        return Double.isFinite(value) && value >= minimum && value <= maximum;
    }

    public record Position(@NotNull Double latitude, @NotNull Double longitude, @NotNull Double accuracy,
                           Double speed, Double heading, @NotNull Instant timestamp) {}
    public record Consent(Boolean consent) {}
}
