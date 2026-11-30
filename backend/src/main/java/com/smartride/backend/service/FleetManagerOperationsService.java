package com.smartride.backend.service;

import com.smartride.backend.dto.FleetAssignmentRequest;
import com.smartride.backend.dto.FleetIssueRequest;
import com.smartride.backend.dto.FleetMaintenanceRequest;
import com.smartride.backend.dto.FleetPasswordChangeRequest;
import com.smartride.backend.dto.FleetPreferencesRequest;
import com.smartride.backend.dto.FleetProfileRequest;
import com.smartride.backend.dto.FleetStatusRequest;
import com.smartride.backend.entity.User;
import com.smartride.backend.enums.RoleName;
import com.smartride.backend.repository.CustomerPortalRepository;
import com.smartride.backend.repository.UserRepository;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.nio.file.Files;
import java.nio.file.Path;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

@Service
public class FleetManagerOperationsService {
    private static final String DRIVER_TRIP_VEHICLE = """
            FROM bookings b
            JOIN vehicles v ON v.id = b.vehicle_id
            LEFT JOIN users vendor ON vendor.id = v.vendor_id AND vendor.role = 'VENDOR'
            LEFT JOIN vendor_profiles vp ON vp.user_id = vendor.id
            LEFT JOIN vendor_applications va ON va.user_id = vendor.id
            LEFT JOIN vendor_documents photo ON photo.id = (
                SELECT d.id FROM vendor_documents d
                WHERE d.application_id = va.id AND d.document_type = 'PROFILE_IMAGE'
                  AND d.content_type IN ('image/png','image/jpeg')
                ORDER BY d.uploaded_at DESC, d.id DESC LIMIT 1
            )
            WHERE b.id = ? AND UPPER(b.booking_type) = 'WITH_DRIVER'
              AND UPPER(b.status) IN ('CONFIRMED','ACTIVE','IN_PROGRESS','COMPLETED','RETURNED')
              AND EXISTS (
                  SELECT 1 FROM fleet_vehicle_assignments a
                  WHERE a.booking_id = b.id AND a.driver_id = ?
                    AND a.status IN ('ACCEPTED','ASSIGNED','IN_PROGRESS','COMPLETED')
              )
            """;
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(FleetManagerOperationsService.class);
    private static final Set<String> ACTIVE_ASSIGNMENTS = Set.of("PENDING", "ACCEPTED", "ASSIGNED", "IN_PROGRESS");
    private static final Set<String> VEHICLE_STATUSES = Set.of(
            "AVAILABLE", "ASSIGNED", "BOOKED", "ON_RENT", "UNDER_MAINTENANCE", "INACTIVE");
    private static final String VEHICLE_CATALOG_CTE = """
            WITH catalog AS (
              SELECT v.id, COALESCE(NULLIF(v.title, ''), CONCAT_WS(' ', v.brand, v.model), 'Vehicle') AS vehicle_name,
                     v.brand, v.model, v.registration_number, v.category, v.daily_rate,
                     v.availability_status, v.approval_status, vendor.full_name AS vendor_name,
                     COALESCE(
                       (SELECT m.secure_url FROM vehicle_media m
                        WHERE m.vehicle_id = v.id AND m.media_type = 'PHOTO'
                        ORDER BY m.id LIMIT 1),
                       (SELECT '/api/v1/vehicles/' || v.id || '/photos/' || m.id
                        FROM vehicle_media m WHERE m.vehicle_id = v.id AND m.media_type = 'PHOTO'
                        ORDER BY m.id LIMIT 1)
                     ) AS image_url,
                     EXISTS (SELECT 1 FROM vehicle_media m
                             WHERE m.vehicle_id = v.id AND m.media_type = 'INSURANCE') AS insurance_on_file,
                     CASE
                       WHEN EXISTS (SELECT 1 FROM bookings b WHERE b.vehicle_id = v.id
                         AND UPPER(b.status) IN ('ACTIVE', 'IN_PROGRESS')
                         AND b.pickup_date <= CURRENT_TIMESTAMP AND b.return_date > CURRENT_TIMESTAMP)
                         THEN 'ON_RENT'
                       WHEN EXISTS (SELECT 1 FROM fleet_maintenance_records m WHERE m.vehicle_id = v.id
                         AND (m.status = 'IN_PROGRESS' OR m.status = 'SCHEDULED'
                           AND m.scheduled_at <= CURRENT_TIMESTAMP
                           AND (m.completed_at IS NULL OR m.completed_at > CURRENT_TIMESTAMP)))
                         THEN 'UNDER_MAINTENANCE'
                       WHEN EXISTS (SELECT 1 FROM bookings b WHERE b.vehicle_id = v.id
                         AND UPPER(b.status) = 'CONFIRMED'
                         AND b.pickup_date <= CURRENT_TIMESTAMP AND b.return_date > CURRENT_TIMESTAMP)
                         THEN 'BOOKED'
                       WHEN EXISTS (SELECT 1 FROM fleet_vehicle_assignments a WHERE a.vehicle_id = v.id
                         AND a.status IN ('PENDING', 'ASSIGNED', 'IN_PROGRESS')
                         AND a.start_at <= CURRENT_TIMESTAMP AND (a.end_at IS NULL OR a.end_at > CURRENT_TIMESTAMP))
                         THEN 'ASSIGNED'
                       WHEN UPPER(COALESCE(v.approval_status, 'PENDING')) <> 'APPROVED'
                         OR UPPER(COALESCE(v.availability_status, 'UNAVAILABLE')) <> 'AVAILABLE'
                         OR UPPER(COALESCE(v.operational_status, 'AVAILABLE')) = 'INACTIVE'
                         THEN 'INACTIVE'
                       ELSE 'AVAILABLE'
                     END AS operational_status
              FROM vehicles v
              JOIN users vendor ON vendor.id = v.vendor_id AND vendor.role = 'VENDOR'
                AND vendor.is_active = TRUE
                AND UPPER(COALESCE(vendor.approval_status, 'PENDING')) = 'APPROVED'
              JOIN fleet_manager_vehicle_access scope ON scope.vehicle_id = v.id AND scope.fleet_manager_id = ?
              WHERE UPPER(COALESCE(v.approval_status, 'PENDING')) = 'APPROVED'
            )
            """;
    private static final String DRIVER_CATALOG_COLUMNS = """
            SELECT driver.id, driver.full_name, driver.email, driver.phone AS mobile_number,
                   application.date_of_birth, application.address, application.city, application.state,
                   application.pincode, application.license_number, application.license_expiry_date,
                   application.experience_years AS driving_experience_years,
                   application.vehicle_categories,
                   CASE WHEN application.profile_photo_storage_key IS NULL THEN FALSE ELSE TRUE END
                       AS profile_photo_available,
                   driver.approval_status,
                   CASE WHEN driver.is_active = FALSE OR UPPER(COALESCE(driver.approval_status, 'PENDING')) <> 'APPROVED'
                             THEN 'INACTIVE'
                        WHEN assignment.status = 'IN_PROGRESS' OR UPPER(booking.status) IN ('ACTIVE','IN_PROGRESS')
                             THEN 'BUSY'
                        WHEN assignment.id IS NOT NULL THEN 'ASSIGNED'
                        WHEN application.license_expiry_date < CURRENT_DATE THEN 'UNAVAILABLE'
                        ELSE 'AVAILABLE' END AS availability,
                   assignment.id AS assignment_id, assignment.booking_id, assignment.status AS assignment_status,
                   assignment.start_at AS assignment_start, assignment.end_at AS assignment_end,
                   vehicle.title AS current_vehicle
            """;
    private static final String DRIVER_CATALOG_FROM = """
            FROM driver_applications application
            JOIN users driver ON driver.id = application.user_id
            LEFT JOIN fleet_vehicle_assignments assignment ON assignment.id = (
                SELECT commitment.id
                FROM fleet_vehicle_assignments commitment
                LEFT JOIN bookings related ON related.id = commitment.booking_id
                WHERE commitment.driver_id = driver.id
                  AND commitment.status IN ('REQUESTED','PENDING','ACCEPTED','ASSIGNED','IN_PROGRESS')
                  AND commitment.trip_finished_at IS NULL
                  AND (commitment.booking_id IS NULL OR UPPER(related.status) IN ('CONFIRMED','ACTIVE','IN_PROGRESS'))
                  AND (commitment.end_at IS NULL OR commitment.end_at > LOCALTIMESTAMP
                       OR commitment.status = 'IN_PROGRESS' OR UPPER(related.status) IN ('ACTIVE','IN_PROGRESS'))
                ORDER BY CASE WHEN commitment.status = 'IN_PROGRESS' OR UPPER(related.status) IN ('ACTIVE','IN_PROGRESS')
                              THEN 0 ELSE 1 END, commitment.start_at, commitment.id
                LIMIT 1
            )
            LEFT JOIN bookings booking ON booking.id = assignment.booking_id
            LEFT JOIN vehicles vehicle ON vehicle.id = assignment.vehicle_id
            WHERE driver.role = 'DRIVER' AND driver.is_active = TRUE
              AND UPPER(COALESCE(driver.approval_status, 'PENDING')) = 'APPROVED'
              AND EXISTS (
                SELECT 1 FROM fleet_manager_vehicle_access scope
                JOIN vehicles fleet_vehicle ON fleet_vehicle.id = scope.vehicle_id
                JOIN users fleet_vendor ON fleet_vendor.id = fleet_vehicle.vendor_id
                WHERE scope.fleet_manager_id = ?
                  AND fleet_vehicle.approval_status = 'APPROVED'
                  AND UPPER(COALESCE(fleet_vehicle.operational_status, 'AVAILABLE')) <> 'INACTIVE'
                  AND fleet_vendor.role = 'VENDOR' AND fleet_vendor.is_active = TRUE
                  AND fleet_vendor.approval_status = 'APPROVED'
                  AND (NOT EXISTS (SELECT 1 FROM fleet_manager_driver_access roster WHERE roster.driver_id = driver.id)
                  OR EXISTS (SELECT 1 FROM fleet_manager_driver_access roster
                  WHERE roster.driver_id = driver.id AND roster.fleet_manager_id = scope.fleet_manager_id))
                  AND POSITION(LOWER(CONCAT(',', REPLACE(TRIM(fleet_vehicle.category), ' ', ''), ','))
                      IN LOWER(CONCAT(',', REPLACE(application.vehicle_categories, ' ', ''), ','))) > 0
              )
            """;
    private static final String DRIVER_CATALOG_FILTERS = """
              AND (? = '%%' OR LOWER(COALESCE(driver.full_name, '')) LIKE ?
                   OR LOWER(COALESCE(driver.email, '')) LIKE ?
                   OR LOWER(COALESCE(driver.phone, '')) LIKE ?
                   OR LOWER(COALESCE(application.license_number, '')) LIKE ?)
              AND (? = '' OR LOWER(COALESCE(application.city, '')) = LOWER(?))
              AND (? = '' OR LOWER(COALESCE(application.state, '')) = LOWER(?))
              AND (? = '' OR LOWER(CONCAT(',', REPLACE(COALESCE(application.vehicle_categories, ''), ' ', ''), ','))
                   LIKE ?)
            """;
    private static final Set<String> MAINTENANCE_TYPES = Set.of(
            "REGULAR_SERVICE", "OIL_CHANGE", "BRAKE_INSPECTION", "TIRE_REPLACEMENT",
            "ENGINE_REPAIR", "ELECTRICAL_REPAIR", "INSURANCE_RENEWAL",
            "FITNESS_CERTIFICATE_RENEWAL", "OTHER");
    private static final Set<String> MAINTENANCE_STATUSES = Set.of("SCHEDULED", "IN_PROGRESS", "COMPLETED", "CANCELLED");
    private final JdbcTemplate jdbc;
    private final UserRepository users;
    private final PasswordEncoder passwordEncoder;
    private final CustomerPortalRepository customerPortalRepository;
    private final CustomerKycDocumentStorage customerKycDocumentStorage;

    public FleetManagerOperationsService(JdbcTemplate jdbc, UserRepository users, PasswordEncoder passwordEncoder,
                                         CustomerPortalRepository customerPortalRepository,
                                         CustomerKycDocumentStorage customerKycDocumentStorage) {
        this.jdbc = jdbc;
        this.users = users;
        this.passwordEncoder = passwordEncoder;
        this.customerPortalRepository = customerPortalRepository;
        this.customerKycDocumentStorage = customerKycDocumentStorage;
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> bookingCustomerDocuments(String email, long bookingId) {
        long customerId = requireVisibleWithoutDriverBooking(requireManager(email).getId(), bookingId);
        Map<String, Map<String, Object>> uploaded = new LinkedHashMap<>();
        for (Map<String, Object> document : customerPortalRepository.findKyc(customerId)) {
            uploaded.put(String.valueOf(document.get("documentcategory")), document);
        }
        return List.of("GOVERNMENT_ID", "DRIVING_LICENSE").stream().map(category -> {
            Map<String, Object> record = uploaded.get(category);
            boolean hasDocument = record != null && Boolean.TRUE.equals(record.get("hasdocument"));
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("document_category", category);
            result.put("document_name", "GOVERNMENT_ID".equals(category)
                    ? "Aadhaar / Government ID" : "Driving Licence");
            result.put("document_type", record == null ? null : record.get("documenttype"));
            result.put("document_original_name", record == null ? null : record.get("documentoriginalname"));
            result.put("upload_status", hasDocument ? "Uploaded" : "Not Uploaded");
            result.put("has_document", hasDocument);
            return result;
        }).toList();
    }

    @Transactional(readOnly = true)
    public KycDocument bookingCustomerDocument(String email, long bookingId, String documentCategory) {
        long customerId = requireVisibleWithoutDriverBooking(requireManager(email).getId(), bookingId);
        String category = documentCategory == null ? "" : documentCategory.trim().toUpperCase(Locale.ROOT);
        if (!"GOVERNMENT_ID".equals(category) && !"DRIVING_LICENSE".equals(category)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unsupported customer document category");
        }
        Map<String, Object> document = customerPortalRepository.kycDocument(customerId, category);
        Object key = document.get("storage_key");
        if (key == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Customer document not uploaded");
        Path path = customerKycDocumentStorage.resolve(String.valueOf(key));
        if (!Files.isRegularFile(path)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Customer document file not found");
        }
        return new KycDocument(path, String.valueOf(document.get("original_name")),
                String.valueOf(document.get("content_type")));
    }

    private long requireVisibleWithoutDriverBooking(long managerId, long bookingId) {
        List<Long> customerIds = jdbc.queryForList("""
                SELECT b.customer_id
                FROM bookings b
                JOIN vehicles v ON v.id = b.vehicle_id
                JOIN users vendor ON vendor.id = v.vendor_id AND vendor.role = 'VENDOR'
                  AND vendor.is_active = TRUE
                  AND UPPER(COALESCE(vendor.approval_status, 'PENDING')) = 'APPROVED'
                JOIN users c ON c.id = b.customer_id AND c.role = 'CUSTOMER'
                WHERE b.id = ? AND UPPER(b.booking_type) = 'WITHOUT_DRIVER'
                  AND UPPER(COALESCE(v.approval_status, 'PENDING')) = 'APPROVED'
                  AND UPPER(COALESCE(v.operational_status, 'AVAILABLE')) <> 'INACTIVE'
                  AND EXISTS (SELECT 1 FROM fleet_manager_vehicle_access scope
                              WHERE scope.vehicle_id = v.id AND scope.fleet_manager_id = ?)
                """, Long.class, bookingId, managerId);
        if (customerIds.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Booking not available");
        }
        return customerIds.get(0);
    }

    public record KycDocument(Path path, String originalName, String contentType) {}

    @Transactional(readOnly = true)
    public Map<String, Object> dashboard(String email) {
        long managerId = requireManager(email).getId();
        Map<String, Object> summary = lowercaseKeys(jdbc.queryForMap("""
                WITH fleet AS (SELECT vehicle_id FROM fleet_manager_vehicle_access WHERE fleet_manager_id = ?)
                SELECT
                  (SELECT COUNT(*) FROM vehicles v JOIN users vendor ON vendor.id = v.vendor_id
                   WHERE v.id IN (SELECT vehicle_id FROM fleet) AND v.approval_status = 'APPROVED'
                     AND COALESCE(v.operational_status, 'AVAILABLE') <> 'INACTIVE'
                     AND vendor.role = 'VENDOR' AND vendor.is_active = TRUE
                     AND vendor.approval_status = 'APPROVED') AS total_vehicles,
                  (SELECT COUNT(*) FROM bookings b JOIN vehicles v ON v.id = b.vehicle_id
                   JOIN users vendor ON vendor.id = v.vendor_id
                   WHERE v.id IN (SELECT vehicle_id FROM fleet) AND v.approval_status = 'APPROVED'
                     AND COALESCE(v.operational_status, 'AVAILABLE') <> 'INACTIVE'
                     AND vendor.role = 'VENDOR' AND vendor.is_active = TRUE
                     AND vendor.approval_status = 'APPROVED'
                     AND UPPER(b.status) = 'CONFIRMED') AS confirmed_bookings,
                  (SELECT COUNT(*) FROM bookings b JOIN vehicles v ON v.id = b.vehicle_id
                   JOIN users vendor ON vendor.id = v.vendor_id
                   WHERE v.id IN (SELECT vehicle_id FROM fleet) AND v.approval_status = 'APPROVED'
                     AND COALESCE(v.operational_status, 'AVAILABLE') <> 'INACTIVE'
                     AND vendor.role = 'VENDOR' AND vendor.is_active = TRUE
                     AND vendor.approval_status = 'APPROVED'
                     AND UPPER(b.status) = 'CONFIRMED' AND UPPER(b.booking_type) = 'WITH_DRIVER'
                   AND NOT EXISTS (SELECT 1 FROM fleet_vehicle_assignments a
                     WHERE a.booking_id = b.id AND a.status IN ('ACCEPTED','ASSIGNED','IN_PROGRESS')))
                     AS pending_driver_assignments,
                  (SELECT COUNT(DISTINCT b.vehicle_id) FROM bookings b
                   JOIN vehicles v ON v.id = b.vehicle_id JOIN users vendor ON vendor.id = v.vendor_id
                   WHERE v.id IN (SELECT vehicle_id FROM fleet) AND v.approval_status = 'APPROVED'
                     AND COALESCE(v.operational_status, 'AVAILABLE') <> 'INACTIVE'
                     AND vendor.role = 'VENDOR' AND vendor.is_active = TRUE
                     AND vendor.approval_status = 'APPROVED'
                     AND UPPER(b.status) IN ('ACTIVE','IN_PROGRESS')) AS vehicles_on_rent,
                  (SELECT COUNT(DISTINCT m.vehicle_id) FROM fleet_maintenance_records m
                   JOIN vehicles v ON v.id = m.vehicle_id JOIN users vendor ON vendor.id = v.vendor_id
                   WHERE v.id IN (SELECT vehicle_id FROM fleet) AND v.approval_status = 'APPROVED'
                     AND COALESCE(v.operational_status, 'AVAILABLE') <> 'INACTIVE'
                     AND vendor.role = 'VENDOR' AND vendor.is_active = TRUE
                     AND vendor.approval_status = 'APPROVED'
                     AND (m.status = 'IN_PROGRESS' OR (m.status = 'SCHEDULED'
                     AND m.scheduled_at <= CURRENT_TIMESTAMP
                     AND (m.completed_at IS NULL OR m.completed_at > CURRENT_TIMESTAMP))))
                     AS vehicles_under_maintenance,
                  (SELECT COUNT(*) FROM driver_applications da JOIN users d ON d.id = da.user_id
                   WHERE d.role = 'DRIVER' AND d.is_active = TRUE
                     AND UPPER(COALESCE(d.approval_status, 'PENDING')) = 'APPROVED') AS total_drivers,
                  (SELECT COUNT(DISTINCT d.id) FROM driver_applications da JOIN users d ON d.id = da.user_id
                   WHERE d.role = 'DRIVER' AND d.is_active = TRUE
                     AND UPPER(COALESCE(d.approval_status, 'PENDING')) = 'APPROVED'
                     AND da.license_expiry_date >= CURRENT_DATE
                     AND NOT EXISTS (SELECT 1 FROM fleet_vehicle_assignments a
                       WHERE a.driver_id = d.id AND a.status IN ('REQUESTED','PENDING','ACCEPTED','ASSIGNED','IN_PROGRESS')
                         AND a.start_at <= CURRENT_TIMESTAMP
                         AND (a.end_at IS NULL OR a.end_at > CURRENT_TIMESTAMP)))
                     AS available_drivers,
                  (SELECT COUNT(*) FROM fleet_maintenance_requests r
                   WHERE r.fleet_manager_id = ? AND r.status IN ('OPEN','IN_PROGRESS'))
                     AS pending_maintenance_requests
                """, managerId, managerId));
        Map<String, Object> result = new LinkedHashMap<>(summary);
        List<Map<String, Object>> confirmed = dashboardConfirmedBookings(managerId);
        result.put("confirmedBookings", confirmed);
        result.put("recentAssignments", dashboardRecentAssignments(managerId));
        result.put("upcomingMaintenance", dashboardUpcomingMaintenance(managerId));
        result.put("activeRentals", dashboardRentals(managerId, false));
        result.put("upcomingVehicleReturns", dashboardRentals(managerId, true));
        result.put("monthlyUtilization", dashboardMonthlyRentalOperations(managerId));
        List<Map<String, Object>> availability = dashboardAvailabilityBreakdown(managerId);
        result.put("availabilityBreakdown", availability);
        result.put("available_vehicles", countForStatus(availability, "AVAILABLE"));
        result.put("bookingStatus", jdbc.queryForList("""
                SELECT UPPER(b.status) AS status, COUNT(*) AS count
                FROM bookings b JOIN vehicles v ON v.id = b.vehicle_id
                JOIN users vendor ON vendor.id = v.vendor_id
                WHERE EXISTS (SELECT 1 FROM fleet_manager_vehicle_access scope WHERE scope.vehicle_id = v.id AND scope.fleet_manager_id = ?)
                  AND v.approval_status = 'APPROVED'
                  AND COALESCE(v.operational_status, 'AVAILABLE') <> 'INACTIVE'
                  AND vendor.role = 'VENDOR' AND vendor.is_active = TRUE
                  AND vendor.approval_status = 'APPROVED'
                GROUP BY UPPER(b.status) ORDER BY UPPER(b.status)
                """, managerId).stream().map(FleetManagerOperationsService::lowercaseKeys).toList());
        result.put("maintenanceBreakdown", maintenanceBreakdown(managerId));
        result.put("alerts", jdbc.queryForList("""
                SELECT id, notification_type, title, message, created_at
                FROM fleet_manager_notifications WHERE user_id = ? AND is_read = FALSE
                ORDER BY created_at DESC LIMIT 5
                """, managerId).stream().map(FleetManagerOperationsService::lowercaseKeys).toList());
        return result;
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> vehicles(String email, String status, String search) {
        return vehicles(email, status, search, "", null, null);
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> vehicles(String email, String status, String search,
                                               String category, LocalDate from, LocalDate to) {
        long managerId = requireManager(email).getId();
        if (from != null && to != null && to.isBefore(from)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Return date must follow the start date");
        }
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime start = from == null ? (to == null ? now : to.atStartOfDay()) : from.atStartOfDay();
        LocalDateTime end = to != null ? to.plusDays(1).atStartOfDay()
                : from != null ? from.plusDays(1).atStartOfDay() : now.plusSeconds(1);
        String normalizedStatus = status == null ? "" : status.trim().toUpperCase(Locale.ROOT);
        Set<String> statuses = Set.of("AVAILABLE", "ASSIGNED", "BOOKED", "ON_RENT", "UNDER_MAINTENANCE", "INACTIVE");
        if (!normalizedStatus.isEmpty() && !statuses.contains(normalizedStatus)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid operational vehicle status");
        }
        String normalizedSearch = search == null ? "" : search.trim().toLowerCase(Locale.ROOT);
        String pattern = "%" + normalizedSearch + "%";
        String sql = """
                SELECT * FROM (
                  SELECT v.id, v.title AS vehicle_name, v.brand, v.model, v.registration_number,
                         v.category, v.vendor_id, vendor.full_name AS vendor_name,
                         (SELECT COALESCE(m.secure_url, '/api/v1/vehicles/' || v.id || '/photos/' || m.id)
                            FROM vehicle_media m WHERE m.vehicle_id = v.id AND m.media_type = 'PHOTO'
                            ORDER BY m.id LIMIT 1) AS image_url,
                         EXISTS (SELECT 1 FROM vehicle_media m WHERE m.vehicle_id = v.id
                            AND m.media_type = 'INSURANCE') AS insurance_on_file,
                         v.approval_status, v.availability_status,
                         CASE
                           WHEN EXISTS (SELECT 1 FROM bookings b WHERE b.vehicle_id = v.id
                             AND UPPER(b.status) IN ('ACTIVE','IN_PROGRESS')
                             AND b.pickup_date < window_end
                             AND (b.return_date > window_start OR b.return_date < CURRENT_TIMESTAMP)) THEN 'ON_RENT'
                           WHEN EXISTS (SELECT 1 FROM fleet_maintenance_records m WHERE m.vehicle_id = v.id
                             AND (m.status = 'IN_PROGRESS' OR m.status = 'SCHEDULED'
                               AND m.scheduled_at < window_end AND (m.completed_at IS NULL OR m.completed_at > window_start)))
                             THEN 'UNDER_MAINTENANCE'
                           WHEN EXISTS (SELECT 1 FROM bookings b WHERE b.vehicle_id = v.id
                             AND UPPER(b.status) IN ('PENDING','CONFIRMED')
                             AND b.pickup_date < window_end AND b.return_date > window_start) THEN 'BOOKED'
                           WHEN EXISTS (SELECT 1 FROM fleet_vehicle_assignments a WHERE a.vehicle_id = v.id
                             AND a.booking_id IS NULL AND a.status IN ('PENDING','ASSIGNED','IN_PROGRESS')
                             AND a.start_at < window_end AND (a.end_at IS NULL OR a.end_at > window_start))
                             THEN 'ASSIGNED'
                           WHEN v.approval_status <> 'APPROVED' OR v.availability_status <> 'AVAILABLE'
                             OR v.operational_status = 'INACTIVE' THEN 'INACTIVE'
                           ELSE 'AVAILABLE'
                         END AS operational_status,
                         (SELECT d.full_name FROM fleet_vehicle_assignments a
                            JOIN users d ON d.id = a.driver_id
                          WHERE a.vehicle_id = v.id
                            AND a.status IN ('PENDING','ASSIGNED','IN_PROGRESS')
                            AND a.start_at < window_end AND (a.end_at IS NULL OR a.end_at > window_start)
                            AND (a.booking_id IS NULL OR EXISTS (SELECT 1 FROM bookings b WHERE b.id = a.booking_id
                                AND UPPER(b.status) IN ('CONFIRMED','ACTIVE','IN_PROGRESS')))
                          ORDER BY a.start_at DESC LIMIT 1) AS assigned_driver
                  FROM vehicles v
                  JOIN users vendor ON vendor.id = v.vendor_id AND vendor.role = 'VENDOR'
                    AND vendor.is_active = TRUE
                    AND UPPER(COALESCE(vendor.approval_status, 'PENDING')) = 'APPROVED'
                  JOIN fleet_manager_vehicle_access scope ON scope.vehicle_id = v.id AND scope.fleet_manager_id = ?
                  CROSS JOIN (SELECT CAST(? AS TIMESTAMP) AS window_start, CAST(? AS TIMESTAMP) AS window_end) date_range
                  WHERE UPPER(COALESCE(v.approval_status, 'PENDING')) = 'APPROVED'
                    AND UPPER(COALESCE(v.operational_status, 'AVAILABLE')) <> 'INACTIVE'
                    AND (? = '' OR LOWER(v.category) = LOWER(?))
                ) scoped
                WHERE (? = '' OR operational_status = ?)
                  AND (? = '%%' OR LOWER(COALESCE(vehicle_name,'')) LIKE ?
                    OR LOWER(COALESCE(registration_number,'')) LIKE ?
                    OR LOWER(COALESCE(brand,'')) LIKE ? OR LOWER(COALESCE(model,'')) LIKE ?)
                ORDER BY vehicle_name, id
                """;
        return jdbc.queryForList(sql, managerId, start, end, category, category,
                normalizedStatus, normalizedStatus,
                normalizedSearch.isEmpty() ? "%%" : pattern,
                pattern, pattern, pattern, pattern)
                .stream().map(FleetManagerOperationsService::lowercaseKeys).toList();
    }

    @Transactional(readOnly = true)
    public Map<String, Object> vehicleCatalog(String email, String status, String search,
                                             String category, int page, int size) {
        long managerId = requireManager(email).getId();
        String normalizedStatus = status == null ? "" : status.trim().toUpperCase(Locale.ROOT);
        if (!normalizedStatus.isEmpty() && !VEHICLE_STATUSES.contains(normalizedStatus)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid vehicle status");
        }
        if (page < 0 || size < 1 || size > 100) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Page must be non-negative and size must be between 1 and 100");
        }
        String normalizedSearch = search == null ? "" : search.trim().toLowerCase(Locale.ROOT);
        String searchPattern = "%" + normalizedSearch + "%";
        String categoryFilter = category == null ? "" : category.trim();
        String filters = """
                WHERE (? = '' OR operational_status = ?)
                  AND (? = '' OR LOWER(COALESCE(category, '')) = LOWER(?))
                  AND (? = '' OR LOWER(COALESCE(vehicle_name, '')) LIKE ?
                    OR LOWER(COALESCE(registration_number, '')) LIKE ?
                    OR LOWER(COALESCE(brand, '')) LIKE ? OR LOWER(COALESCE(model, '')) LIKE ?)
                """;
        Object[] filterArgs = {
                managerId, normalizedStatus, normalizedStatus, categoryFilter, categoryFilter,
                normalizedSearch, searchPattern, searchPattern, searchPattern, searchPattern
        };
        Long total = jdbc.queryForObject(VEHICLE_CATALOG_CTE + "SELECT COUNT(*) FROM catalog " + filters,
                Long.class, filterArgs);
        List<Map<String, Object>> items = jdbc.queryForList(VEHICLE_CATALOG_CTE
                        + "SELECT * FROM catalog " + filters
                        + " ORDER BY vehicle_name, id LIMIT ? OFFSET ?",
                managerId, normalizedStatus, normalizedStatus, categoryFilter, categoryFilter,
                normalizedSearch, searchPattern, searchPattern, searchPattern, searchPattern,
                size, (long) page * size).stream()
                .map(FleetManagerOperationsService::lowercaseKeys)
                .toList();
        List<Map<String, Object>> categories = jdbc.queryForList(VEHICLE_CATALOG_CTE + """
                SELECT DISTINCT category FROM catalog
                WHERE category IS NOT NULL AND TRIM(category) <> ''
                ORDER BY category
                """, managerId).stream()
                .map(FleetManagerOperationsService::lowercaseKeys)
                .toList();
        long totalElements = total == null ? 0 : total;
        long totalPages = (totalElements + size - 1) / size;
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("items", items);
        result.put("categories", categories.stream().map(row -> row.get("category")).toList());
        result.put("page", page);
        result.put("size", size);
        result.put("totalElements", totalElements);
        result.put("totalPages", totalPages);
        result.put("hasNext", page + 1 < totalPages);
        result.put("hasPrevious", page > 0);
        return result;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> vehicleDetails(String email, long vehicleId) {
        long managerId = requireManager(email).getId();
        try {
            return lowercaseKeys(jdbc.queryForMap(VEHICLE_CATALOG_CTE + """
                    SELECT catalog.*, v.subcategory, v."year" AS model_year, v.color, v.fuel_type,
                           v.transmission, v.seating_capacity, v.mileage, v.features, v.description,
                           v.hourly_rate, v.with_driver_rate, v.security_deposit, v.city, v.location,
                           v.operational_status AS stored_operational_status
                    FROM catalog JOIN vehicles v ON v.id = catalog.id
                    WHERE catalog.id = ?
                    """, managerId, vehicleId));
        } catch (org.springframework.dao.EmptyResultDataAccessException exception) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Vehicle not found");
        }
    }

    @Transactional(readOnly = true)
    public Map<String, Object> driverCatalog(String email, String search, String category,
                                             String city, String state, int page, int size) {
        long managerId = requireManager(email).getId();
        if (page < 0 || size < 1 || size > 100) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Page must be non-negative and size must be between 1 and 100");
        }

        String normalizedSearch = search == null ? "" : search.trim().toLowerCase(Locale.ROOT);
        String searchPattern = normalizedSearch.isEmpty() ? "%%" : "%" + normalizedSearch + "%";
        String normalizedCategory = category == null ? "" : category.trim().toLowerCase(Locale.ROOT);
        String compactCategory = normalizedCategory.replaceAll("\\s+", "");
        String categoryPattern = "%," + compactCategory + ",%";
        String normalizedCity = city == null ? "" : city.trim();
        String normalizedState = state == null ? "" : state.trim();
        Object[] filterArgs = {
                managerId, searchPattern, searchPattern, searchPattern, searchPattern, searchPattern,
                normalizedCity, normalizedCity, normalizedState, normalizedState,
                normalizedCategory, categoryPattern
        };

        Long total = jdbc.queryForObject("SELECT COUNT(*) " + DRIVER_CATALOG_FROM + DRIVER_CATALOG_FILTERS,
                Long.class, filterArgs);
        Object[] pageArgs = java.util.Arrays.copyOf(filterArgs, filterArgs.length + 2);
        pageArgs[filterArgs.length] = size;
        pageArgs[filterArgs.length + 1] = (long) page * size;
        List<Map<String, Object>> items = jdbc.queryForList(DRIVER_CATALOG_COLUMNS + DRIVER_CATALOG_FROM
                        + DRIVER_CATALOG_FILTERS
                        + " ORDER BY LOWER(driver.full_name), driver.id LIMIT ? OFFSET ?",
                pageArgs).stream().map(FleetManagerOperationsService::lowercaseKeys).toList();

        List<String> categories = jdbc.queryForList("""
                        SELECT DISTINCT application.vehicle_categories
                        FROM driver_applications application
                        JOIN users driver ON driver.id = application.user_id
                        WHERE driver.role = 'DRIVER' AND driver.is_active = TRUE
                          AND UPPER(COALESCE(driver.approval_status, 'PENDING')) = 'APPROVED'
                        """, String.class).stream()
                .flatMap(value -> java.util.Arrays.stream(value.split(",")))
                .map(String::trim).filter(value -> !value.isEmpty()).distinct().sorted().toList();
        List<String> cities = jdbc.queryForList("""
                SELECT DISTINCT application.city
                FROM driver_applications application
                JOIN users driver ON driver.id = application.user_id
                WHERE driver.role = 'DRIVER' AND driver.is_active = TRUE
                  AND UPPER(COALESCE(driver.approval_status, 'PENDING')) = 'APPROVED'
                  AND application.city IS NOT NULL AND BTRIM(application.city) <> ''
                ORDER BY application.city
                """, String.class);
        List<String> states = jdbc.queryForList("""
                SELECT DISTINCT application.state
                FROM driver_applications application
                JOIN users driver ON driver.id = application.user_id
                WHERE driver.role = 'DRIVER' AND driver.is_active = TRUE
                  AND UPPER(COALESCE(driver.approval_status, 'PENDING')) = 'APPROVED'
                  AND application.state IS NOT NULL AND BTRIM(application.state) <> ''
                ORDER BY application.state
                """, String.class);

        long totalElements = total == null ? 0 : total;
        long totalPages = (totalElements + size - 1) / size;
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("items", items);
        result.put("categories", categories);
        result.put("cities", cities);
        result.put("states", states);
        result.put("page", page);
        result.put("size", size);
        result.put("totalElements", totalElements);
        result.put("totalPages", totalPages);
        return result;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> driverDetails(String email, long driverId) {
        long managerId = requireManager(email).getId();
        requireDriverVisibleToManager(managerId, driverId);
        List<Map<String, Object>> rows = jdbc.queryForList(DRIVER_CATALOG_COLUMNS + DRIVER_CATALOG_FROM
                + " AND driver.id = ?", managerId, driverId);
        if (rows.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Driver not found");
        }
        return lowercaseKeys(rows.get(0));
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> drivers(String email, String search) {
        long managerId = requireManager(email).getId();
        String normalizedSearch = search == null ? "" : search.trim().toLowerCase(Locale.ROOT);
        String pattern = "%" + normalizedSearch + "%";
        return jdbc.queryForList("""
                SELECT d.id, d.full_name AS name, d.email, d.phone,
                       CASE WHEN da.license_expiry_date IS NULL OR da.license_expiry_date < CURRENT_DATE
                         THEN 'UNAVAILABLE' WHEN EXISTS (
                         SELECT 1 FROM fleet_vehicle_assignments a WHERE a.driver_id = d.id
                           AND a.status IN ('REQUESTED','PENDING','ACCEPTED','ASSIGNED','IN_PROGRESS')
                       ) THEN 'ASSIGNED' ELSE 'AVAILABLE' END AS availability,
                       (SELECT v.title FROM fleet_vehicle_assignments a
                          JOIN vehicles v ON v.id = a.vehicle_id
                        WHERE a.driver_id = d.id
                          AND a.status IN ('REQUESTED','PENDING','ACCEPTED','ASSIGNED','IN_PROGRESS')
                        ORDER BY a.start_at DESC LIMIT 1) AS current_vehicle,
                       (SELECT a.id FROM fleet_vehicle_assignments a
                        WHERE a.driver_id = d.id AND a.fleet_manager_id = ?
                          AND a.status IN ('REQUESTED','PENDING','ACCEPTED','ASSIGNED','IN_PROGRESS')
                        ORDER BY a.start_at DESC LIMIT 1) AS current_assignment,
                       'ACTIVE' AS account_status,
                       d.approval_status AS approval_status,
                       da.license_expiry_date
                FROM users d
                JOIN driver_applications da ON da.user_id = d.id
                WHERE d.role = 'DRIVER' AND d.is_active = TRUE
                  AND UPPER(COALESCE(d.approval_status, 'PENDING')) = 'APPROVED'
                  AND EXISTS (
                    SELECT 1 FROM fleet_manager_vehicle_access scope
                    JOIN vehicles fleet_vehicle ON fleet_vehicle.id = scope.vehicle_id
                    JOIN users vendor ON vendor.id = fleet_vehicle.vendor_id
                    WHERE scope.fleet_manager_id = ?
                      AND fleet_vehicle.approval_status = 'APPROVED'
                      AND UPPER(COALESCE(fleet_vehicle.operational_status, 'AVAILABLE')) <> 'INACTIVE'
                      AND vendor.role = 'VENDOR' AND vendor.is_active = TRUE
                      AND vendor.approval_status = 'APPROVED'
                      AND POSITION(LOWER(CONCAT(',', REPLACE(TRIM(fleet_vehicle.category), ' ', ''), ','))
                          IN LOWER(CONCAT(',', REPLACE(da.vehicle_categories, ' ', ''), ','))) > 0
                  )
                  AND (? = '%%' OR LOWER(d.full_name) LIKE ? OR LOWER(d.email) LIKE ? OR d.phone LIKE ?)
                ORDER BY d.full_name, d.id
                """, managerId, managerId,
                normalizedSearch.isEmpty() ? "%%" : pattern, pattern, pattern, pattern);
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> driverAssignments(String email, long driverId) {
        long managerId = requireManager(email).getId();
        requireDriverVisibleToManager(managerId, driverId);
        return jdbc.queryForList("""
                SELECT a.id, a.booking_id, a.vehicle_id, v.title AS vehicle_name, v.registration_number,
                       a.start_at, a.end_at, a.location, a.purpose, a.notes, a.status, a.created_at
                FROM fleet_vehicle_assignments a JOIN vehicles v ON v.id = a.vehicle_id
                WHERE a.fleet_manager_id = ? AND a.driver_id = ?
                ORDER BY a.start_at DESC, a.id DESC LIMIT 200
                """, managerId, driverId).stream().map(FleetManagerOperationsService::lowercaseKeys).toList();
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> assignments(String email, String status, int limit) {
        return assignments(requireManager(email).getId(), status, limit);
    }

    private static final String CONFIRMED_BOOKINGS = """
            SELECT b.id AS booking_id, b.vehicle_id, b.customer_id, c.full_name AS customer_name,
                   c.phone AS customer_phone, c.email AS customer_email, v.title AS vehicle_name,
                   v.registration_number, v.category, b.pickup_date, b.return_date, b.pickup_location,
                   b.status AS booking_status, b.booking_type, b.driver_required, b.payment_status, b.amount,
                   a.id AS assignment_id, d.id AS driver_id, d.full_name AS driver_name,
                   COALESCE(a.status, 'UNASSIGNED') AS assignment_status
            FROM bookings b JOIN vehicles v ON v.id = b.vehicle_id
            JOIN users vendor ON vendor.id = v.vendor_id AND vendor.role = 'VENDOR'
                AND vendor.is_active = TRUE AND vendor.approval_status = 'APPROVED'
            JOIN users c ON c.id = b.customer_id
            LEFT JOIN vendor_applications va ON va.user_id = vendor.id
            LEFT JOIN fleet_vehicle_assignments a ON a.booking_id = b.id
                AND a.status IN ('ACCEPTED','ASSIGNED','IN_PROGRESS')
            LEFT JOIN users d ON d.id = a.driver_id
            WHERE v.approval_status = 'APPROVED'
              AND COALESCE(v.operational_status, 'AVAILABLE') <> 'INACTIVE'
              AND UPPER(b.status) = 'CONFIRMED'
              AND EXISTS (SELECT 1 FROM fleet_manager_vehicle_access scope
                          WHERE scope.vehicle_id = v.id AND scope.fleet_manager_id = ?)
            """;

    @Transactional(readOnly = true)
    public List<Map<String, Object>> confirmedBookings(String email) {
        long managerId = requireManager(email).getId();
        return jdbc.queryForList(CONFIRMED_BOOKINGS + " ORDER BY b.pickup_date, b.id", managerId)
                .stream().map(FleetManagerOperationsService::lowercaseKeys).toList();
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> bookingRequests(String email, String status, String search,
                                                     LocalDate pickupFrom, LocalDate pickupTo, Long bookingId) {
        long managerId = requireManager(email).getId();
        String normalizedStatus = status == null ? "" : status.trim().toUpperCase(Locale.ROOT);
        if (!normalizedStatus.isEmpty()
                && !Set.of("ALL", "PENDING", "CONFIRMED", "ACTIVE", "COMPLETED", "REJECTED", "DRIVER_ASSIGNMENT_PENDING",
                "DRIVER_ASSIGNED", "WITHOUT_DRIVER").contains(normalizedStatus)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unsupported booking status filter");
        }
        if (pickupFrom != null && pickupTo != null && pickupTo.isBefore(pickupFrom)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Pickup end date must not precede the start date");
        }

        StringBuilder sql = new StringBuilder("""
                SELECT b.id, b.booking_type, b.driver_required, b.status AS booking_status, b.payment_status, b.amount,
                       b.pickup_date, b.return_date, b.pickup_location, b.return_location,
                       b.vendor_rejection_reason AS rejection_reason,
                       c.full_name AS customer_name, c.phone AS customer_phone, c.email AS customer_email,
                       v.id AS vehicle_id,
                       COALESCE(NULLIF(v.title, 'Vehicle'), NULLIF(v.name, ''), NULLIF(v.title, ''),
                                NULLIF(CONCAT_WS(' ', v.brand, v.model), ''), 'Vehicle') AS vehicle_name,
                       v.brand, v.model, v.registration_number, v.category, v.security_deposit,
                       COALESCE(NULLIF(va.business_name, ''), vendor.full_name) AS vendor_name,
                       EXISTS (SELECT 1 FROM fleet_manager_vehicle_access access
                               WHERE access.vehicle_id = v.id AND access.fleet_manager_id = ?) AS can_assign_driver,
                       a.id AS assignment_id, d.id AS driver_id, d.full_name AS driver_name, d.phone AS driver_phone,
                       COALESCE(a.fleet_manager_id = ? AND a.status IN ('REQUESTED','PENDING','ACCEPTED','ASSIGNED')
                           AND a.trip_started_at IS NULL, FALSE) AS can_cancel_assignment,
                       CASE WHEN d.id IS NOT NULL THEN a.rejection_reason END AS driver_rejection_reason,
                       d.email AS driver_email, da.license_number, da.license_expiry_date,
                       da.experience_years AS driving_experience_years, da.vehicle_categories,
                       CASE WHEN da.profile_photo_storage_key IS NULL THEN NULL
                            ELSE CONCAT('/api/fleet-manager/drivers/catalog/', d.id, '/documents/PHOTO')
                       END AS driver_profile_photo_url,
                       CASE WHEN a.status IN ('REQUESTED','PENDING') THEN 'PENDING_DRIVER_RESPONSE'
                            WHEN a.status = 'REJECTED' THEN 'REJECTED'
                            WHEN a.status = 'CANCELLED' THEN 'CANCELLED'
                            WHEN a.status IN ('ACCEPTED','ASSIGNED','IN_PROGRESS','COMPLETED') THEN 'ACCEPTED'
                            ELSE 'NOT_ASSIGNED' END AS driver_assignment_status
                FROM bookings b
                JOIN vehicles v ON v.id = b.vehicle_id
                JOIN users vendor ON vendor.id = v.vendor_id AND vendor.role = 'VENDOR'
                  AND vendor.is_active = TRUE
                  AND UPPER(COALESCE(vendor.approval_status, 'PENDING')) = 'APPROVED'
                LEFT JOIN vendor_applications va ON va.user_id = vendor.id
                JOIN users c ON c.id = b.customer_id AND c.role = 'CUSTOMER'
                LEFT JOIN fleet_vehicle_assignments a ON a.id = (
                    SELECT selected.id FROM fleet_vehicle_assignments selected
                    WHERE selected.booking_id = b.id
                      AND selected.status IN ('REQUESTED','PENDING','REJECTED','ACCEPTED','ASSIGNED','IN_PROGRESS','COMPLETED','CANCELLED')
                    ORDER BY selected.created_at DESC, selected.id DESC LIMIT 1
                )
                LEFT JOIN users d ON d.id = a.driver_id AND a.status <> 'CANCELLED'
                LEFT JOIN driver_applications da ON da.user_id = d.id
                WHERE UPPER(COALESCE(v.approval_status, 'PENDING')) = 'APPROVED'
                  AND UPPER(COALESCE(v.operational_status, 'AVAILABLE')) <> 'INACTIVE'
                  AND EXISTS (SELECT 1 FROM fleet_manager_vehicle_access scope
                              WHERE scope.vehicle_id = v.id AND scope.fleet_manager_id = ?)
                """);
        List<Object> args = new ArrayList<>();
        args.add(managerId);
        args.add(managerId);
        args.add(managerId);
        if (bookingId != null) {
            sql.append(" AND b.id = ?");
            args.add(bookingId);
        }
        if ("DRIVER_ASSIGNMENT_PENDING".equals(normalizedStatus)) {
            sql.append(" AND a.status IN ('REQUESTED','PENDING')");
        } else if ("DRIVER_ASSIGNED".equals(normalizedStatus)) {
            sql.append(" AND a.status IN ('ACCEPTED','ASSIGNED','IN_PROGRESS')");
        } else if ("ACTIVE".equals(normalizedStatus)) {
            sql.append(" AND UPPER(b.status) IN ('ACTIVE','IN_PROGRESS')");
        } else if ("WITHOUT_DRIVER".equals(normalizedStatus)) {
            sql.append(" AND UPPER(COALESCE(b.booking_type, '')) = 'WITHOUT_DRIVER'");
        } else if (!normalizedStatus.isEmpty() && !"ALL".equals(normalizedStatus)) {
            sql.append(" AND UPPER(b.status) = ?");
            args.add(normalizedStatus);
        }
        if (pickupFrom != null) {
            sql.append(" AND CAST(b.pickup_date AS DATE) >= ?");
            args.add(pickupFrom);
        }
        if (pickupTo != null) {
            sql.append(" AND CAST(b.pickup_date AS DATE) <= ?");
            args.add(pickupTo);
        }
        String normalizedSearch = search == null ? "" : search.trim().toLowerCase(Locale.ROOT);
        if (!normalizedSearch.isEmpty()) {
            String pattern = "%" + normalizedSearch + "%";
            sql.append("""
                     AND (CAST(b.id AS VARCHAR) LIKE ? OR LOWER(COALESCE(c.full_name, '')) LIKE ?
                          OR LOWER(COALESCE(c.email, '')) LIKE ? OR LOWER(COALESCE(c.phone, '')) LIKE ?
                          OR LOWER(COALESCE(NULLIF(v.title, 'Vehicle'), NULLIF(v.name, ''),
                                             NULLIF(v.title, ''), '')) LIKE ?
                          OR LOWER(COALESCE(v.brand, '')) LIKE ? OR LOWER(COALESCE(v.model, '')) LIKE ?
                          OR LOWER(COALESCE(v.registration_number, '')) LIKE ?
                          OR LOWER(COALESCE(NULLIF(va.business_name, ''), vendor.full_name, '')) LIKE ?)
                    """);
            args.addAll(List.of(pattern, pattern, pattern, pattern, pattern, pattern, pattern, pattern, pattern));
        }
        sql.append(" ORDER BY b.pickup_date, b.id");
        return jdbc.queryForList(sql.toString(), args.toArray())
                .stream().map(FleetManagerOperationsService::lowercaseKeys).toList();
    }

    @Transactional
    public Map<String, Object> reviewBookingRequest(String email, long bookingId, String decision, String reason) {
        requireManager(email);
        String normalizedDecision = decision == null ? "" : decision.trim().toUpperCase(Locale.ROOT);
        if (!Set.of("CONFIRMED", "REJECTED").contains(normalizedDecision)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unsupported booking decision");
        }
        String cleanedReason = blankToNull(reason);
        if ("REJECTED".equals(normalizedDecision) && cleanedReason == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A rejection reason is required");
        }
        if (cleanedReason != null && cleanedReason.length() > 1000) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The rejection reason is too long");
        }

        long vehicleId = bookingVehicle(bookingId);
        jdbc.queryForObject("SELECT id FROM vehicles WHERE id = ? FOR UPDATE", Long.class, vehicleId);
        Map<String, Object> booking = jdbc.queryForList("""
                SELECT b.id, b.status, b.booking_type, b.payment_status, b.amount, b.pickup_date, b.return_date,
                       b.customer_id, v.id AS vehicle_id, v.title AS vehicle_name,
                       UPPER(COALESCE(v.approval_status, 'PENDING')) AS vehicle_approval,
                       UPPER(COALESCE(v.availability_status, 'UNAVAILABLE')) AS vehicle_availability,
                       UPPER(COALESCE(v.operational_status, 'AVAILABLE')) AS operational_status
                FROM bookings b JOIN vehicles v ON v.id = b.vehicle_id
                WHERE b.id = ?
                FOR UPDATE
                """, bookingId).stream().findFirst()
                .map(FleetManagerOperationsService::lowercaseKeys)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Booking not found"));
        if (!"PENDING".equalsIgnoreCase(String.valueOf(booking.get("status")))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Only pending booking requests can be reviewed");
        }

        if ("CONFIRMED".equals(normalizedDecision)) {
            BookingKyc.requireDocumentsUploaded(jdbc, booking.get("booking_type"), booking.get("customer_id"));
            if (!"APPROVED".equals(booking.get("vehicle_approval"))) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "A booking can only be confirmed for an approved vehicle");
            }
            if (!"AVAILABLE".equals(booking.get("vehicle_availability"))
                    || "INACTIVE".equals(booking.get("operational_status"))) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "This vehicle is not available for booking");
            }
            if (!(booking.get("amount") instanceof Number amount) || amount.doubleValue() <= 0) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "This booking has an invalid payment amount");
            }
            Boolean conflict = jdbc.queryForObject("""
                    SELECT EXISTS (
                        SELECT 1 FROM bookings other
                        WHERE other.vehicle_id = ? AND other.id <> ?
                          AND UPPER(other.status) IN ('CONFIRMED','ACTIVE','IN_PROGRESS')
                          AND other.pickup_date < ? AND other.return_date > ?
                    ) OR EXISTS (
                        SELECT 1 FROM fleet_maintenance_records m
                        WHERE m.vehicle_id = ? AND m.status IN ('SCHEDULED','IN_PROGRESS')
                          AND m.scheduled_at < ? AND (m.completed_at IS NULL OR m.completed_at > ?)
                    ) OR EXISTS (
                        SELECT 1 FROM fleet_vehicle_assignments a
                        WHERE a.vehicle_id = ? AND a.booking_id IS NULL
                          AND a.status IN ('PENDING','ASSIGNED','IN_PROGRESS')
                          AND a.start_at < ? AND (a.end_at IS NULL OR a.end_at > ?)
                    )
                    """, Boolean.class,
                    vehicleId, bookingId, booking.get("return_date"), booking.get("pickup_date"),
                    vehicleId, booking.get("return_date"), booking.get("pickup_date"),
                    vehicleId, booking.get("return_date"), booking.get("pickup_date"));
            if (Boolean.TRUE.equals(conflict)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "This vehicle is unavailable during the requested dates");
            }
        }

        int updated = jdbc.update("""
                UPDATE bookings SET status = ?, vendor_rejection_reason = ?
                WHERE id = ? AND UPPER(status) = 'PENDING'
                """, normalizedDecision, "REJECTED".equals(normalizedDecision) ? cleanedReason : null, bookingId);
        if (updated != 1) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This booking request has already been reviewed");
        }
        jdbc.update("""
                INSERT INTO customer_notifications (customer_id, title, message)
                VALUES (?, ?, ?)
                """, booking.get("customer_id"),
                "CONFIRMED".equals(normalizedDecision) ? "Booking confirmed" : "Booking rejected",
                "CONFIRMED".equals(normalizedDecision)
                        ? "Your booking for " + booking.get("vehicle_name") + " was confirmed by the Fleet Manager."
                        : "Your booking for " + booking.get("vehicle_name") + " was rejected by the Fleet Manager. Reason: " + cleanedReason);
        return Map.of("bookingId", bookingId, "status", normalizedDecision);
    }

    private Map<String, Object> confirmedBooking(long managerId, long bookingId) {
        return jdbc.queryForList(CONFIRMED_BOOKINGS + " AND b.id = ?", managerId, bookingId)
                .stream().findFirst().map(FleetManagerOperationsService::lowercaseKeys).orElseThrow(() ->
                        new ResponseStatusException(HttpStatus.CONFLICT, "Booking must be confirmed"));
    }

    private long bookingVehicle(long bookingId) {
        return jdbc.queryForList("""
                SELECT b.vehicle_id FROM bookings b
                JOIN vehicles v ON v.id = b.vehicle_id
                JOIN users vendor ON vendor.id = v.vendor_id
                WHERE b.id = ? AND v.approval_status = 'APPROVED'
                  AND COALESCE(v.operational_status, 'AVAILABLE') <> 'INACTIVE'
                  AND vendor.role = 'VENDOR' AND vendor.is_active = TRUE
                  AND vendor.approval_status = 'APPROVED'
                """, Long.class, bookingId).stream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Booking not found"));
    }

    private List<Map<String, Object>> eligibleDrivers(long managerId, long bookingId, Long driverId) {
        boolean debug = LOG.isDebugEnabled();
        List<Map<String, Object>> candidates = jdbc.queryForList("""
                WITH candidates AS (
                    SELECT d.id, d.full_name AS name, d.phone, d.approval_status, da.experience_years,
                           da.license_expiry_date, da.vehicle_categories,
                           'AVAILABLE' AS availability_status,
                           CASE WHEN da.profile_photo_storage_key IS NOT NULL
                                THEN CONCAT('/api/fleet-manager/drivers/catalog/', d.id, '/documents/PHOTO')
                           END AS profile_photo_url,
                           CONCAT(
                             CASE WHEN UPPER(COALESCE(d.approval_status, 'PENDING')) <> 'APPROVED' THEN 'NOT_APPROVED ' ELSE '' END,
                             CASE WHEN d.is_active IS NOT TRUE THEN 'INACTIVE ' ELSE '' END,
                             CASE WHEN da.user_id IS NULL THEN 'NO_DRIVER_APPLICATION ' ELSE '' END,
                             CASE WHEN NULLIF(TRIM(v.category), '') IS NULL
                                OR POSITION(LOWER(CONCAT(',', REPLACE(TRIM(v.category), ' ', ''), ','))
                                   IN LOWER(CONCAT(',', REPLACE(COALESCE(da.vehicle_categories, ''), ' ', ''), ','))) = 0
                                THEN 'CATEGORY_MISMATCH ' ELSE '' END,
                             CASE WHEN NULLIF(TRIM(da.license_number), '') IS NULL OR da.license_expiry_date IS NULL
                                THEN 'LICENCE_MISSING '
                                WHEN da.license_expiry_date < GREATEST(CURRENT_DATE, CAST(b.return_date AS DATE))
                                THEN 'LICENCE_EXPIRES_BEFORE_RETURN ' ELSE '' END,
                             CASE WHEN EXISTS (SELECT 1 FROM fleet_manager_driver_access scope WHERE scope.driver_id = d.id)
                                AND NOT EXISTS (SELECT 1 FROM fleet_manager_driver_access scope
                                    WHERE scope.driver_id = d.id AND scope.fleet_manager_id = ?)
                                THEN 'OTHER_FLEET ' ELSE '' END,
                             CASE WHEN EXISTS (
                                 SELECT 1 FROM fleet_vehicle_assignments x LEFT JOIN bookings other ON other.id = x.booking_id
                                 WHERE x.driver_id = d.id
                                   AND x.status IN ('REQUESTED','PENDING','ACCEPTED','ASSIGNED','IN_PROGRESS')
                                   AND x.booking_id IS DISTINCT FROM b.id
                                   AND (x.booking_id IS NULL OR UPPER(other.status) IN ('CONFIRMED','ACTIVE','IN_PROGRESS'))
                                   AND ((x.start_at < b.return_date AND (x.end_at IS NULL OR x.end_at > b.pickup_date))
                                      OR UPPER(other.status) IN ('ACTIVE','IN_PROGRESS') AND other.return_date < LOCALTIMESTAMP)
                             ) THEN 'OVERLAPPING_ASSIGNMENT ' ELSE '' END,
                             CASE WHEN b.return_date <= LOCALTIMESTAMP THEN 'BOOKING_ENDED ' ELSE '' END,
                             CASE WHEN UPPER(COALESCE(v.availability_status, 'UNAVAILABLE')) <> 'AVAILABLE'
                                THEN 'VEHICLE_UNAVAILABLE ' ELSE '' END,
                             CASE WHEN UPPER(COALESCE(v.approval_status, 'PENDING')) <> 'APPROVED'
                                OR UPPER(COALESCE(v.operational_status, 'AVAILABLE')) = 'INACTIVE'
                                OR NOT EXISTS (SELECT 1 FROM users vendor WHERE vendor.id = v.vendor_id
                                    AND vendor.role = 'VENDOR' AND vendor.is_active AND vendor.approval_status = 'APPROVED')
                                THEN 'VEHICLE_OR_VENDOR_INACTIVE ' ELSE '' END
                           ) AS exclusions
                    FROM bookings b JOIN vehicles v ON v.id = b.vehicle_id
                    JOIN users d ON d.role = 'DRIVER'
                    LEFT JOIN driver_applications da ON da.user_id = d.id
                    WHERE b.id = ? AND (CAST(? AS BIGINT) IS NULL OR d.id = ?)
                )
                SELECT * FROM candidates WHERE exclusions = '' OR ?
                ORDER BY name, id
                """, managerId, bookingId, driverId, driverId, debug);
        List<Map<String, Object>> eligible = new ArrayList<>();
        for (Map<String, Object> candidate : candidates) {
            Map<String, Object> driver = lowercaseKeys(candidate);
            String exclusions = (String) driver.remove("exclusions");
            if (exclusions.isEmpty()) {
                eligible.add(driver);
            } else {
                LOG.debug("Booking {} excluded driver {} ({})", bookingId, driver.get("id"), exclusions.trim());
            }
        }
        return eligible;
    }

    private void requireBookingVehicleGrant(long managerId, long vehicleId, boolean lock) {
        String sql = """
                SELECT vehicle_id FROM fleet_manager_vehicle_access
                WHERE fleet_manager_id = ? AND vehicle_id = ?
                """;
        if (jdbc.queryForList(sql + (lock ? " FOR UPDATE" : ""), Long.class, managerId, vehicleId).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "You do not have access to assign drivers to this vehicle");
        }
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> eligibleBookingDrivers(String email, long bookingId) {
        long managerId = requireManager(email).getId();
        requireBookingVehicleGrant(managerId, bookingVehicle(bookingId), false);
        Map<String, Object> booking = confirmedBooking(managerId, bookingId);
        if (!"WITH_DRIVER".equalsIgnoreCase(String.valueOf(booking.get("booking_type")))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "This booking does not require a driver");
        }
        Boolean activeAssignmentExists = jdbc.queryForObject("""
                SELECT EXISTS (
                    SELECT 1 FROM fleet_vehicle_assignments
                    WHERE booking_id = ? AND status IN ('REQUESTED','PENDING','ACCEPTED','ASSIGNED','IN_PROGRESS')
                )
                """, Boolean.class, bookingId);
        if (Boolean.TRUE.equals(activeAssignmentExists)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "A driver assignment request is already active for this booking");
        }
        return eligibleDrivers(managerId, bookingId, null);
    }

    @Transactional
    public Map<String, Object> assignBookingDriver(String email, long bookingId, long driverId) {
        long managerId = requireManager(email).getId();
        long vehicleId = bookingVehicle(bookingId);
        requireBookingVehicleGrant(managerId, vehicleId, true);
        jdbc.queryForObject("SELECT id FROM vehicles WHERE id = ? FOR UPDATE", Long.class, vehicleId);
        jdbc.queryForObject("SELECT id FROM bookings WHERE id = ? FOR UPDATE", Long.class, bookingId);
        Map<String, Object> booking = confirmedBooking(managerId, bookingId);
        if (!"WITH_DRIVER".equalsIgnoreCase(String.valueOf(booking.get("booking_type")))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "A driver can only be requested for a WITH_DRIVER booking");
        }
        Map<String, Object> existingAssignment = jdbc.queryForList("""
                SELECT id, driver_id, status FROM fleet_vehicle_assignments
                WHERE booking_id = ? AND status IN ('REQUESTED','PENDING','ACCEPTED','ASSIGNED','IN_PROGRESS')
                ORDER BY created_at DESC, id DESC LIMIT 1
                """, bookingId).stream().findFirst().orElse(null);
        if (existingAssignment != null) {
            if (((Number) existingAssignment.get("driver_id")).longValue() == driverId
                    && "REQUESTED".equals(existingAssignment.get("status"))) {
                return Map.of("bookingId", bookingId, "assignmentId", existingAssignment.get("id"),
                        "assignmentStatus", "PENDING_DRIVER_RESPONSE");
            }
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "A driver is already selected for this booking");
        }
        requireApprovedDriver(driverId);
        jdbc.queryForObject("SELECT id FROM users WHERE id = ? FOR UPDATE", Long.class, driverId);
        if (eligibleDrivers(managerId, bookingId, driverId).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Driver is unavailable or has invalid credentials");
        }
        Boolean conflict = jdbc.queryForObject("""
                SELECT EXISTS (
                    SELECT 1 FROM bookings other JOIN bookings b ON b.id = ?
                    WHERE other.vehicle_id = b.vehicle_id AND other.id <> b.id
                      AND UPPER(other.status) IN ('CONFIRMED','ACTIVE','IN_PROGRESS')
                      AND other.pickup_date < b.return_date
                      AND (other.return_date > b.pickup_date
                           OR UPPER(other.status) IN ('ACTIVE','IN_PROGRESS') AND other.return_date < LOCALTIMESTAMP)
                ) OR EXISTS (
                    SELECT 1 FROM fleet_maintenance_records m JOIN bookings b ON b.id = ?
                    WHERE m.vehicle_id = b.vehicle_id AND (m.status = 'IN_PROGRESS'
                      OR m.status = 'SCHEDULED' AND m.scheduled_at < b.return_date
                        AND (m.completed_at IS NULL OR m.completed_at > b.pickup_date))
                ) OR EXISTS (
                    SELECT 1 FROM fleet_vehicle_assignments x JOIN bookings b ON b.id = ?
                    WHERE x.vehicle_id = b.vehicle_id AND x.booking_id IS NULL
                      AND x.status IN ('PENDING','ASSIGNED','IN_PROGRESS')
                      AND x.start_at < b.return_date AND (x.end_at IS NULL OR x.end_at > b.pickup_date)
                ) OR EXISTS (
                    SELECT 1 FROM vehicles v JOIN bookings b ON b.vehicle_id = v.id
                    WHERE b.id = ? AND (v.approval_status <> 'APPROVED' OR v.operational_status = 'INACTIVE')
                )
                """, Boolean.class, bookingId, bookingId, bookingId, bookingId);
        if (Boolean.TRUE.equals(conflict)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Vehicle is unavailable during the booking");
        }
        long assignmentId = insertAndReturnId("""
                INSERT INTO fleet_vehicle_assignments
                    (booking_id, fleet_manager_id, vehicle_id, driver_id, start_at, end_at, location, purpose, status)
                SELECT id, ?, vehicle_id, ?, pickup_date, return_date, COALESCE(pickup_location, ''),
                       'Customer booking', 'REQUESTED' FROM bookings WHERE id = ?
                """, managerId, driverId, bookingId);
        jdbc.update("UPDATE bookings SET driver_assignment_status = 'REQUESTED' WHERE id = ?", bookingId);
        String customerMessage = "A driver has been selected for your booking and is being asked to accept the assignment.";
        String driverMessage = "You have a new SmartRide booking assignment request. Accept or reject it from your dashboard.";
        String managerMessage = "The driver assignment request was sent. The booking is not assigned until the driver accepts.";
        long customerId = ((Number) booking.get("customer_id")).longValue();
        jdbc.update("""
                INSERT INTO customer_notifications (customer_id, title, message) VALUES (?, ?, ?)
                """, customerId, "Driver assignment pending", customerMessage);
        notify(driverId, "DRIVER_ASSIGNMENT", "New booking", driverMessage);
        notify(managerId, "DRIVER_ASSIGNMENT", "Driver assignment pending", managerMessage);
        queueAssignmentEmail(assignmentId, customerId, "SmartRide driver assignment pending", customerMessage);
        queueAssignmentEmail(assignmentId, driverId, "New SmartRide booking assignment request", driverMessage);
        if (Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT COALESCE((SELECT email_notifications FROM fleet_manager_preferences WHERE user_id = ?), TRUE)
                """, Boolean.class, managerId))) {
            queueAssignmentEmail(assignmentId, managerId, "SmartRide driver assignment pending", managerMessage);
        }
        return Map.of("bookingId", bookingId, "assignmentId", assignmentId,
                "assignmentStatus", "PENDING_DRIVER_RESPONSE");
    }

    private void queueAssignmentEmail(long assignmentId, long recipientId, String subject, String message) {
        jdbc.update("""
                INSERT INTO fleet_assignment_email_outbox (assignment_id, recipient_id, subject, message)
                VALUES (?, ?, ?, ?)
                """, assignmentId, recipientId, subject, message);
    }

    @Transactional(readOnly = true)
    public Map<String, Object> driverTripDetails(String email, long bookingId) {
        long driverId = requireApprovedDriver(email).getId();
        return jdbc.queryForList("""
                SELECT b.id AS booking_id, b.pickup_location, b.return_location,
                       v.id AS vehicle_id, v.title AS vehicle_name, v.brand, v.model,
                       v.registration_number, v.category AS vehicle_category,
                       NULLIF(TRIM(v.location), '') AS vehicle_location,
                       NULLIF(TRIM(v.pickup_location), '') AS vehicle_pickup_location,
                       NULLIF(TRIM(v.city), '') AS vehicle_city,
                       COALESCE(NULLIF(TRIM(vp.business_name), ''), NULLIF(TRIM(va.business_name), ''),
                                NULLIF(TRIM(vendor.full_name), '')) AS vendor_name,
                       COALESCE(NULLIF(TRIM(vp.business_phone), ''), NULLIF(TRIM(va.business_mobile), ''),
                                NULLIF(TRIM(vendor.phone), '')) AS vendor_phone,
                       COALESCE(NULLIF(TRIM(vp.business_email), ''), NULLIF(TRIM(va.business_email), ''),
                                NULLIF(TRIM(vendor.email), '')) AS vendor_email,
                       NULLIF(CONCAT_WS(', ',
                           COALESCE(NULLIF(TRIM(vp.address), ''), NULLIF(TRIM(va.business_address), '')),
                           COALESCE(NULLIF(TRIM(vp.city), ''), NULLIF(TRIM(va.city), '')),
                           COALESCE(NULLIF(TRIM(vp.state), ''), NULLIF(TRIM(va.state), '')),
                           COALESCE(NULLIF(TRIM(vp.pin_code), ''), NULLIF(TRIM(va.pincode), ''))), '') AS vendor_address,
                       CASE WHEN photo.secure_url LIKE 'https://%' THEN photo.secure_url END AS vendor_photo_url,
                       photo.id IS NOT NULL AS vendor_photo_available
                """ + DRIVER_TRIP_VEHICLE, bookingId, driverId).stream().findFirst()
                .map(FleetManagerOperationsService::lowercaseKeys)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Trip not found"));
    }

    @Transactional(readOnly = true)
    public VendorTripPhoto driverTripVendorPhoto(String email, long bookingId) {
        long driverId = requireApprovedDriver(email).getId();
        return jdbc.query("SELECT photo.storage_key, photo.content_type " + DRIVER_TRIP_VEHICLE
                        + " AND photo.id IS NOT NULL AND (photo.secure_url IS NULL OR photo.secure_url NOT LIKE 'https://%')",
                (row, index) -> new VendorTripPhoto(row.getString(1), row.getString(2)), bookingId, driverId)
                .stream().findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Vendor photo not found"));
    }

    public record VendorTripPhoto(String storageKey, String contentType) {}

    @Transactional(readOnly = true)
    public Map<String, Object> driverBookings(String email) {
        User driver = requireApprovedDriver(email);
        List<Map<String, Object>> bookings = jdbc.queryForList("""
                SELECT b.id AS booking_id, b.status, b.payment_status, b.amount, b.created_at AS booking_date, b.pickup_date, b.return_date, b.pickup_location,
                       b.return_location, v.title AS vehicle_name, v.brand, v.model, v.registration_number,
                       c.full_name AS customer_name,
                       CASE WHEN UPPER(b.status) <> 'CANCELLED' THEN c.phone END AS customer_phone,
                       CASE WHEN UPPER(b.status) <> 'CANCELLED' THEN c.email END AS customer_email,
                       a.id AS assignment_id,
                       'ACCEPTED' AS assignment_status, a.accepted_at, a.trip_started_at, a.trip_finished_at
                FROM fleet_vehicle_assignments a JOIN bookings b ON b.id = a.booking_id
                JOIN vehicles v ON v.id = b.vehicle_id JOIN users c ON c.id = b.customer_id
                WHERE a.driver_id = ? AND a.status IN ('ACCEPTED','ASSIGNED','IN_PROGRESS','COMPLETED')
                  AND UPPER(b.booking_type) = 'WITH_DRIVER'
                  AND UPPER(b.status) IN ('CONFIRMED','ACTIVE','IN_PROGRESS','COMPLETED','RETURNED','CANCELLED')
                ORDER BY b.pickup_date DESC
                """, driver.getId()).stream()
                .map(FleetManagerOperationsService::lowercaseKeys).toList();
        List<Map<String, Object>> assignmentRequests = jdbc.queryForList("""
                SELECT a.id AS assignment_id, a.booking_id,
                       CASE WHEN a.status IN ('REQUESTED','PENDING') THEN 'PENDING_DRIVER_RESPONSE'
                            WHEN a.status = 'REJECTED' THEN 'REJECTED'
                            ELSE a.status END AS assignment_status,
                       b.amount, b.status, a.rejection_reason, b.pickup_date, b.return_date, b.pickup_location, b.return_location,
                       v.title AS vehicle_name, v.brand, v.model, v.registration_number, v.category AS vehicle_category,
                       c.full_name AS customer_name, c.phone AS customer_phone, c.email AS customer_email
                FROM fleet_vehicle_assignments a
                JOIN bookings b ON b.id = a.booking_id
                JOIN vehicles v ON v.id = b.vehicle_id
                JOIN users c ON c.id = b.customer_id
                WHERE a.driver_id = ? AND UPPER(b.booking_type) = 'WITH_DRIVER'
                  AND (a.status = 'REJECTED' OR a.status IN ('REQUESTED','PENDING') AND UPPER(b.status) = 'CONFIRMED')
                ORDER BY a.created_at DESC, a.id DESC
                """, driver.getId()).stream()
                .map(FleetManagerOperationsService::lowercaseKeys).toList();
        List<Map<String, Object>> notifications = jdbc.queryForList("""
                SELECT id, title, message, created_at FROM fleet_manager_notifications
                WHERE user_id = ? AND notification_type = 'DRIVER_ASSIGNMENT'
                ORDER BY id DESC LIMIT 20
                """, driver.getId()).stream()
                .map(FleetManagerOperationsService::lowercaseKeys).toList();
        return Map.of("bookings", bookings,
                "assignmentRequests", assignmentRequests.stream()
                        .filter(row -> "PENDING_DRIVER_RESPONSE".equals(row.get("assignment_status"))).toList(),
                "rejectedAssignments", assignmentRequests.stream()
                        .filter(row -> "REJECTED".equals(row.get("assignment_status"))).toList(),
                "notifications", notifications);
    }

    @Transactional
    public Map<String, Object> respondToDriverAssignment(String email, long assignmentId, String decision, String reason) {
        User driver = requireApprovedDriver(email);
        String normalizedDecision = decision == null ? "" : decision.trim().toUpperCase(Locale.ROOT);
        if (!Set.of("ACCEPTED", "REJECTED").contains(normalizedDecision)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose ACCEPTED or REJECTED");
        }

        String rejectionReason = "REJECTED".equals(normalizedDecision) ? blankToNull(reason) : null;
        if ("REJECTED".equals(normalizedDecision) && rejectionReason == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A rejection reason is required");
        }
        if (rejectionReason != null && rejectionReason.length() > 500) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Rejection reason must be at most 500 characters");
        }
        if (jdbc.queryForList("""
                SELECT b.id FROM bookings b JOIN fleet_vehicle_assignments a ON a.booking_id = b.id
                WHERE a.id = ? AND a.driver_id = ? FOR UPDATE OF b
                """, Long.class, assignmentId, driver.getId()).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Assignment request not found");
        }
        Map<String, Object> assignment = jdbc.queryForList("""
                SELECT a.id, a.booking_id, a.fleet_manager_id, a.vehicle_id, a.status,
                       b.status AS booking_status, b.booking_type, b.customer_id
                FROM fleet_vehicle_assignments a
                JOIN bookings b ON b.id = a.booking_id
                WHERE a.id = ? AND a.driver_id = ? AND a.booking_id IS NOT NULL
                FOR UPDATE OF a
                """, assignmentId, driver.getId()).stream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Assignment request not found"));
        long bookingId = ((Number) assignment.get("booking_id")).longValue();
        long managerId = ((Number) assignment.get("fleet_manager_id")).longValue();
        Boolean fleetAuthorized = jdbc.queryForObject("""
                SELECT EXISTS (
                    SELECT 1 FROM fleet_manager_vehicle_access
                    WHERE fleet_manager_id = ? AND vehicle_id = ?
                )
                """, Boolean.class, managerId, assignment.get("vehicle_id"));
        if (!Boolean.TRUE.equals(fleetAuthorized)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "The booking is no longer authorized for this Fleet Manager");
        }
        if (!Set.of("REQUESTED", "PENDING").contains(
                String.valueOf(assignment.get("status")).toUpperCase(Locale.ROOT))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This assignment request is no longer pending");
        }
        if (!"CONFIRMED".equalsIgnoreCase(String.valueOf(assignment.get("booking_status")))
                || !"WITH_DRIVER".equalsIgnoreCase(String.valueOf(assignment.get("booking_type")))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "This booking is no longer eligible for a driver assignment");
        }

        if ("ACCEPTED".equals(normalizedDecision)) {
            jdbc.queryForObject("SELECT id FROM users WHERE id = ? FOR UPDATE", Long.class, driver.getId());
            Boolean activeAssignmentExists = jdbc.queryForObject("""
                    SELECT EXISTS (
                        SELECT 1 FROM fleet_vehicle_assignments
                        WHERE booking_id = ? AND id <> ? AND status IN ('REQUESTED','PENDING','ACCEPTED','ASSIGNED','IN_PROGRESS')
                    )
                    """, Boolean.class, bookingId, assignmentId);
            if (Boolean.TRUE.equals(activeAssignmentExists)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "Another active driver assignment already exists for this booking");
            }
            requireBookingVehicleGrant(managerId, bookingVehicle(bookingId), false);
            if (eligibleDrivers(managerId, bookingId, driver.getId()).isEmpty()) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "You are no longer available or eligible for this booking");
            }
        }

        jdbc.update("""
                UPDATE fleet_vehicle_assignments SET status = ?, rejection_reason = ?,
                    accepted_at = CASE WHEN ? = 'ACCEPTED' THEN LOCALTIMESTAMP ELSE accepted_at END,
                    updated_at = CURRENT_TIMESTAMP
                WHERE id = ? AND driver_id = ? AND status IN ('REQUESTED','PENDING')
                """, normalizedDecision, rejectionReason, normalizedDecision, assignmentId, driver.getId());
        boolean accepted = "ACCEPTED".equals(normalizedDecision);
        jdbc.update("UPDATE bookings SET driver_assignment_status = ?, driver_id = ? WHERE id = ?",
                normalizedDecision, accepted ? driver.getId() : null, bookingId);
        String title = "ACCEPTED".equals(normalizedDecision)
                ? "Driver accepted assignment" : "Driver rejected assignment";
        String message = "Driver #" + driver.getId() + " " + normalizedDecision.toLowerCase(Locale.ROOT)
                + " the request for booking #" + bookingId + ".";
        notify(managerId, "DRIVER_ASSIGNMENT", title, rejectionReason == null ? message : message + " Reason: " + rejectionReason);
        if (accepted) {
            notifyBookingCustomer(assignment.get("customer_id"), title,
                    "Your driver accepted booking #" + bookingId + ". Driver details are available in My Bookings.");
        }
        notify(driver.getId(), "DRIVER_ASSIGNMENT", title, "Booking #" + bookingId + " assignment " + normalizedDecision.toLowerCase(Locale.ROOT) + ".");
        return Map.of("assignmentId", assignmentId, "bookingId", bookingId,
                "assignmentStatus", normalizedDecision);
    }

    private User requireApprovedDriver(String email) {
        return users.findByEmail(email.toLowerCase(Locale.ROOT))
                .filter(user -> user.getRole() == RoleName.DRIVER && user.isActive()
                        && "APPROVED".equalsIgnoreCase(user.getApprovalStatus()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN));
    }

    @Transactional
    public void recordDriverTrip(String email, long bookingId, boolean finish) {
        long driverId = requireApprovedDriver(email).getId();
        long vehicleId = jdbc.queryForList("""
                SELECT b.vehicle_id FROM bookings b JOIN fleet_vehicle_assignments a ON a.booking_id = b.id
                WHERE b.id = ? AND a.driver_id = ? AND a.status IN ('ACCEPTED','ASSIGNED','IN_PROGRESS','COMPLETED')
                """, Long.class, bookingId, driverId).stream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN));
        jdbc.queryForObject("SELECT id FROM vehicles WHERE id = ? FOR UPDATE", Long.class, vehicleId);
        jdbc.queryForObject("SELECT id FROM bookings WHERE id = ? FOR UPDATE", Long.class, bookingId);
        var booking = jdbc.queryForList("""
                SELECT b.status, b.payment_status, b.customer_id, a.id, a.fleet_manager_id,
                       a.trip_started_at, a.trip_finished_at,
                       b.pickup_date <= LOCALTIMESTAMP AND b.return_date > LOCALTIMESTAMP AS pickup_open
                FROM bookings b JOIN fleet_vehicle_assignments a ON a.booking_id = b.id
                WHERE b.id = ? AND a.driver_id = ? AND a.driver_id = b.driver_id
                  AND UPPER(b.booking_type) = 'WITH_DRIVER'
                  AND a.status IN ('ACCEPTED','ASSIGNED','IN_PROGRESS','COMPLETED')
                ORDER BY a.created_at DESC, a.id DESC LIMIT 1
                """, bookingId, driverId).stream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN));
        String status = String.valueOf(booking.get("status")).toUpperCase(Locale.ROOT);
        if (finish ? "COMPLETED".equals(status) && booking.get("trip_finished_at") != null
                : booking.get("trip_started_at") != null) return;
        boolean active = Set.of("ACTIVE", "IN_PROGRESS").contains(status);
        if (finish ? !active || booking.get("trip_started_at") == null : !active && !"CONFIRMED".equals(status)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This trip status change is unavailable");
        }
        if (finish) {
            jdbc.update("""
                    UPDATE fleet_vehicle_assignments SET status = 'COMPLETED',
                        trip_finished_at = COALESCE(trip_finished_at, LOCALTIMESTAMP),
                        updated_at = CURRENT_TIMESTAMP WHERE id = ?
                    """, booking.get("id"));
            jdbc.update("UPDATE bookings SET status = 'COMPLETED' WHERE id = ?", bookingId);
        } else {
            if (!active && !"PAID".equalsIgnoreCase(String.valueOf(booking.get("payment_status")))) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Payment is required before starting the trip");
            }
            if (!active && !Boolean.TRUE.equals(booking.get("pickup_open"))) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Start the trip during the booking's pickup window");
            }
            jdbc.queryForObject("SELECT id FROM users WHERE id = ? FOR UPDATE", Long.class, driverId);
            if (Boolean.TRUE.equals(jdbc.queryForObject("""
                    SELECT EXISTS (
                        SELECT 1 FROM bookings other
                        WHERE other.id <> ? AND UPPER(other.status) IN ('ACTIVE','IN_PROGRESS')
                          AND (other.vehicle_id = ? OR EXISTS (
                              SELECT 1 FROM fleet_vehicle_assignments x
                              WHERE x.booking_id = other.id AND x.driver_id = ?
                                AND x.status IN ('ACCEPTED','ASSIGNED','IN_PROGRESS')
                          ))
                    ) OR EXISTS (
                        SELECT 1 FROM fleet_maintenance_records
                        WHERE vehicle_id = ? AND (status = 'IN_PROGRESS'
                          OR status = 'SCHEDULED' AND scheduled_at <= LOCALTIMESTAMP)
                    ) OR EXISTS (
                        SELECT 1 FROM fleet_vehicle_assignments
                        WHERE booking_id IS NULL AND driver_id = ? AND status = 'IN_PROGRESS'
                    )
                    """, Boolean.class, bookingId, vehicleId, driverId, vehicleId, driverId))) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "The driver or vehicle is currently unavailable");
            }
            jdbc.update("""
                    UPDATE fleet_vehicle_assignments SET status = 'IN_PROGRESS', trip_started_at = LOCALTIMESTAMP,
                        updated_at = CURRENT_TIMESTAMP WHERE id = ?
                    """, booking.get("id"));
            jdbc.update("UPDATE bookings SET status = 'ACTIVE' WHERE id = ?", bookingId);
        }
        String title = finish ? "Trip completed" : "Trip started";
        String message = "The trip for booking #" + bookingId + (finish ? " is complete." : " has started.");
        notify(((Number) booking.get("fleet_manager_id")).longValue(), "DRIVER_ASSIGNMENT", title, message);
        notifyBookingCustomer(booking.get("customer_id"), title, message);
    }

    private void notifyBookingCustomer(Object customerId, String title, String message) {
        jdbc.update("INSERT INTO customer_notifications (customer_id, title, message) VALUES (?, ?, ?)",
                customerId, title, message);
    }

    @Transactional
    public Map<String, Object> createAssignment(String email, FleetAssignmentRequest request) {
        long managerId = requireManager(email).getId();
        if (request.endAt() != null && !request.endAt().isAfter(request.startAt())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Assignment end must be after its start");
        }
        requireApprovedVehicle(request.vehicleId());
        requireBookingVehicleGrant(managerId, request.vehicleId(), true);
        requireApprovedDriver(request.driverId());
        LocalDate licenseValidThrough = request.endAt() == null
                ? LocalDate.now() : request.endAt().toLocalDate();
        requireDriverQualifiedForVehicle(request.driverId(), request.vehicleId(), licenseValidThrough);
        jdbc.queryForObject("SELECT id FROM vehicles WHERE id = ? FOR UPDATE", Long.class, request.vehicleId());
        jdbc.queryForObject("SELECT id FROM users WHERE id = ? FOR UPDATE", Long.class, request.driverId());
        ensureVehicleEligible(request.vehicleId());
        ensureAssignmentWindowAvailable(request.vehicleId(), request.driverId(),
                request.startAt(), request.endAt(), null);

        Long id = insertAndReturnId("""
                INSERT INTO fleet_vehicle_assignments
                    (fleet_manager_id, vehicle_id, driver_id, start_at, end_at, location, purpose, notes, status)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'ASSIGNED')
                """, managerId, request.vehicleId(), request.driverId(), request.startAt(),
                request.endAt(), request.location().trim(), request.purpose().trim(), blankToNull(request.notes()));
        jdbc.update("UPDATE vehicles SET operational_status = 'ASSIGNED' WHERE id = ?",
                request.vehicleId());
        notify(managerId, "DRIVER_ASSIGNMENT", "Vehicle assigned",
                "A driver and vehicle assignment has been created.");
        return assignmentById(managerId, id);
    }

    @Transactional
    public Map<String, Object> updateAssignmentStatus(String email, long assignmentId, String status) {
        long managerId = requireManager(email).getId();
        String normalized = status == null ? "" : status.trim().toUpperCase(Locale.ROOT);
        if (!Set.of("IN_PROGRESS", "COMPLETED", "CANCELLED").contains(normalized)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid assignment status");
        }
        Map<String, Object> assignment = assignmentById(managerId, assignmentId);
        if (assignment.get("booking_id") != null) {
            if (!"CANCELLED".equals(normalized)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "The assigned driver manages trip status");
            }
            long bookingId = ((Number) assignment.get("booking_id")).longValue();
            long vehicleId = ((Number) assignment.get("vehicle_id")).longValue();
            requireBookingVehicleGrant(managerId, vehicleId, true);
            Map<String, Object> booking = jdbc.queryForMap("""
                    SELECT status, customer_id FROM bookings WHERE id = ? FOR UPDATE
                    """, bookingId);
            if (!"CONFIRMED".equalsIgnoreCase(String.valueOf(booking.get("status"))) || jdbc.update("""
                    UPDATE fleet_vehicle_assignments SET status = 'CANCELLED', updated_at = LOCALTIMESTAMP
                    WHERE id = ? AND fleet_manager_id = ? AND trip_started_at IS NULL
                      AND status IN ('REQUESTED','PENDING','ACCEPTED','ASSIGNED')
                    """, assignmentId, managerId) != 1) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "This driver assignment can no longer be cancelled");
            }
            jdbc.update("UPDATE bookings SET driver_id = NULL, driver_assignment_status = 'CANCELLED' WHERE id = ?", bookingId);
            String message = "The driver assignment for booking #" + bookingId + " was cancelled.";
            notify(((Number) assignment.get("driver_id")).longValue(), "DRIVER_ASSIGNMENT", "Assignment cancelled", message);
            notifyBookingCustomer(booking.get("customer_id"), "Driver assignment cancelled", message);
            return assignmentById(managerId, assignmentId);
        }
        String current = String.valueOf(assignment.get("status")).toUpperCase(Locale.ROOT);
        if (!ACTIVE_ASSIGNMENTS.contains(current)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This assignment is already closed");
        }
        jdbc.update("""
                UPDATE fleet_vehicle_assignments SET status = ?, updated_at = CURRENT_TIMESTAMP
                WHERE id = ? AND fleet_manager_id = ?
                """, normalized, assignmentId, managerId);
        if ("COMPLETED".equals(normalized) || "CANCELLED".equals(normalized)) {
            refreshOperationalStatus(((Number) assignment.get("vehicle_id")).longValue());
        }
        notify(managerId, "VEHICLE_ASSIGNMENT", "Assignment updated",
                "Assignment #" + assignmentId + " is now " + normalized.toLowerCase(Locale.ROOT) + ".");
        return assignmentById(managerId, assignmentId);
    }

    @Transactional
    public Map<String, Object> updateVehicleOperationalStatus(String email, long vehicleId, String status) {
        requireManager(email);
        Map<String, Object> vehicle = vehicleDetails(email, vehicleId);
        String normalized = status == null ? "" : status.trim().toUpperCase(Locale.ROOT);
        if (!Set.of("AVAILABLE", "INACTIVE").contains(normalized)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Operational status can only be manually set to AVAILABLE or INACTIVE");
        }
        if ("AVAILABLE".equals(normalized)) {
            ensureVehicleEligibleForManualAvailability(vehicleId);
        }
        jdbc.update("UPDATE vehicles SET operational_status = ? WHERE id = ?", normalized, vehicleId);
        vehicle.put("operational_status", normalized);
        vehicle.put("stored_operational_status", normalized);
        return vehicle;
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> activeRentals(String email, int limit) {
        return rentals(requireManager(email).getId(), limit, false);
    }

    @Transactional(readOnly = true)
    public Map<String, Object> rentalById(String email, long bookingId) {
        requireManager(email);
        bookingVehicle(bookingId);
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT b.id AS booking_id, b.vehicle_id, v.title AS vehicle_name,
                       v.registration_number, b.customer_id, c.full_name AS customer_name, c.phone AS customer_phone,
                       COALESCE(b.picked_up_at, b.pickup_date) AS rental_start_date, b.return_date AS expected_return_date,
                       b.returned_at, (UPPER(b.status) IN ('ACTIVE','IN_PROGRESS') AND b.return_date < LOCALTIMESTAMP) AS overdue,
                       b.pickup_location, b.return_location, b.status AS rental_status,
                       (SELECT d.full_name FROM fleet_vehicle_assignments a JOIN users d ON d.id = a.driver_id
                        WHERE a.vehicle_id = v.id AND a.booking_id = b.id
                          AND a.status IN ('ACCEPTED','ASSIGNED','IN_PROGRESS')
                        ORDER BY a.start_at DESC LIMIT 1) AS driver_name,
                       (SELECT a.id FROM fleet_vehicle_assignments a
                        WHERE a.vehicle_id = v.id AND a.booking_id = b.id
                          AND a.status IN ('ACCEPTED','ASSIGNED','IN_PROGRESS')
                        ORDER BY a.start_at DESC LIMIT 1) AS assignment_id
                FROM bookings b JOIN vehicles v ON v.id = b.vehicle_id
                JOIN users vendor ON vendor.id = v.vendor_id AND vendor.role = 'VENDOR'
                  AND vendor.is_active = TRUE AND vendor.approval_status = 'APPROVED'
                LEFT JOIN users c ON c.id = b.customer_id
                WHERE v.approval_status = 'APPROVED' AND v.operational_status <> 'INACTIVE'
                  AND b.id = ?
                  AND UPPER(b.status) IN ('ACTIVE','IN_PROGRESS','COMPLETED','RETURNED')
                """, bookingId);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Rental not found");
        return rows.get(0);
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> maintenance(String email, String status, int limit) {
        return maintenance(requireManager(email).getId(), status, limit);
    }

    @Transactional
    public Map<String, Object> createMaintenance(String email, FleetMaintenanceRequest request) {
        long managerId = requireManager(email).getId();
        String type = normalizeMaintenanceType(request.maintenanceType());
        if (!MAINTENANCE_TYPES.contains(type)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid maintenance type");
        }
        requireApprovedVehicle(request.vehicleId());
        jdbc.queryForObject("SELECT id FROM vehicles WHERE id = ? FOR UPDATE", Long.class, request.vehicleId());
        ensureNoActiveRental(request.vehicleId());
        if (Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM bookings WHERE vehicle_id = ?
                  AND UPPER(status) IN ('CONFIRMED','ACTIVE','IN_PROGRESS')
                  AND pickup_date <= ? AND return_date > ?)
                """, Boolean.class, request.vehicleId(), request.scheduledAt(), request.scheduledAt()))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Maintenance overlaps a confirmed booking");
        }
        Integer open = jdbc.queryForObject("""
                SELECT COUNT(*) FROM fleet_maintenance_records
                WHERE vehicle_id = ? AND status IN ('SCHEDULED','IN_PROGRESS')
                """, Integer.class, request.vehicleId());
        if (open != null && open > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Vehicle already has open maintenance");
        }
        Long id = insertAndReturnId("""
                INSERT INTO fleet_maintenance_records
                    (fleet_manager_id, vehicle_id, maintenance_type, description, scheduled_at,
                     service_provider, estimated_cost, notes, status)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'SCHEDULED')
                """, managerId, request.vehicleId(), type, request.description().trim(),
                request.scheduledAt(), blankToNull(request.serviceProvider()), request.estimatedCost(),
                blankToNull(request.notes()));
        jdbc.update("UPDATE vehicles SET operational_status = 'UNDER_MAINTENANCE' WHERE id = ?",
                request.vehicleId());
        notify(managerId, "MAINTENANCE_DUE", "Maintenance scheduled",
                "Maintenance #" + id + " has been scheduled.");
        return maintenanceById(managerId, id);
    }

    @Transactional
    public Map<String, Object> updateMaintenanceStatus(String email, long id, FleetStatusRequest request) {
        long managerId = requireManager(email).getId();
        String status = request.status().trim().toUpperCase(Locale.ROOT);
        if (!MAINTENANCE_STATUSES.contains(status)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid maintenance status");
        }
        Map<String, Object> record = maintenanceById(managerId, id);
        if ("COMPLETED".equals(status) && request.actualCost() != null
                && request.actualCost().compareTo(BigDecimal.ZERO) < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Actual cost cannot be negative");
        }
        jdbc.update("""
                UPDATE fleet_maintenance_records
                SET status = ?, notes = COALESCE(?, notes), actual_cost = COALESCE(?, actual_cost),
                    completed_at = CASE WHEN ? = 'COMPLETED' THEN CURRENT_TIMESTAMP
                                        WHEN ? = 'CANCELLED' THEN completed_at ELSE NULL END,
                    updated_at = CURRENT_TIMESTAMP
                WHERE id = ? AND fleet_manager_id = ?
                """, status, blankToNull(request.notes()), request.actualCost(), status, status, id, managerId);
        if ("COMPLETED".equals(status) || "CANCELLED".equals(status)) {
            refreshOperationalStatus(((Number) record.get("vehicle_id")).longValue());
        } else {
            jdbc.update("UPDATE vehicles SET operational_status = 'UNDER_MAINTENANCE' WHERE id = ?",
                    record.get("vehicle_id"));
        }
        notify(managerId, "MAINTENANCE_UPDATE", "Maintenance updated",
                "Maintenance #" + id + " is now " + status.toLowerCase(Locale.ROOT) + ".");
        return maintenanceById(managerId, id);
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> maintenanceRequests(String email, String status) {
        long managerId = requireManager(email).getId();
        String normalized = status == null ? "" : status.trim().toUpperCase(Locale.ROOT);
        return jdbc.queryForList("""
                SELECT r.id, r.vehicle_id, v.title AS vehicle_name, v.registration_number,
                       reporter.full_name AS reported_by, r.description, r.priority, r.status,
                       r.notes, r.created_at, r.updated_at
                FROM fleet_maintenance_requests r
                JOIN vehicles v ON v.id = r.vehicle_id
                JOIN users reporter ON reporter.id = r.reported_by
                WHERE r.fleet_manager_id = ? AND (? = '' OR r.status = ?)
                ORDER BY r.created_at DESC LIMIT 300
                """, managerId, normalized, normalized);
    }

    @Transactional
    public Map<String, Object> createMaintenanceRequest(String email, FleetIssueRequest request) {
        long managerId = requireManager(email).getId();
        requireApprovedVehicle(request.vehicleId());
        String priority = request.priority().trim().toUpperCase(Locale.ROOT);
        if (!Set.of("LOW", "MEDIUM", "HIGH", "CRITICAL").contains(priority)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid issue priority");
        }
        Long id = insertAndReturnId("""
                INSERT INTO fleet_maintenance_requests
                    (fleet_manager_id, vehicle_id, reported_by, description, priority)
                VALUES (?, ?, ?, ?, ?)
                """, managerId, request.vehicleId(), managerId,
                request.description().trim(), priority);
        notify(managerId, "VEHICLE_ISSUE", "Vehicle issue reported",
                "Issue #" + id + " was reported for vehicle #" + request.vehicleId() + ".");
        return maintenanceRequestById(managerId, id);
    }

    @Transactional
    public Map<String, Object> updateMaintenanceRequest(String email, long id, FleetStatusRequest request) {
        long managerId = requireManager(email).getId();
        String status = request.status().trim().toUpperCase(Locale.ROOT);
        if (!Set.of("OPEN", "IN_PROGRESS", "RESOLVED", "CANCELLED").contains(status)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid maintenance request status");
        }
        maintenanceRequestById(managerId, id);
        jdbc.update("""
                UPDATE fleet_maintenance_requests SET status = ?, notes = COALESCE(?, notes),
                    updated_at = CURRENT_TIMESTAMP WHERE id = ? AND fleet_manager_id = ?
                """, status, blankToNull(request.notes()), id, managerId);
        return maintenanceRequestById(managerId, id);
    }

    @Transactional(readOnly = true)
    public Map<String, Object> utilization(String email, LocalDate from, LocalDate to) {
        long managerId = requireManager(email).getId();
        LocalDate start = from == null ? LocalDate.now().minusDays(29) : from;
        LocalDate end = to == null ? LocalDate.now() : to;
        if (end.isBefore(start) || ChronoUnit.DAYS.between(start, end) > 366) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Select a date range of at most 367 days");
        }
        LocalDateTime rangeStart = start.atStartOfDay();
        LocalDateTime rangeEnd = end.plusDays(1).atStartOfDay();
        long periodDays = ChronoUnit.DAYS.between(start, end.plusDays(1));
        List<Map<String, Object>> vehicles = jdbc.queryForList("""
                SELECT v.id, v.title AS vehicle_name, v.category
                FROM vehicles v JOIN users vendor ON vendor.id = v.vendor_id
                WHERE v.approval_status = 'APPROVED'
                  AND v.availability_status = 'AVAILABLE'
                  AND COALESCE(v.operational_status, 'AVAILABLE') <> 'INACTIVE'
                  AND vendor.role = 'VENDOR' AND vendor.is_active = TRUE
                  AND vendor.approval_status = 'APPROVED'
                ORDER BY v.title
                """);
        Map<Long, Map<String, Object>> byVehicle = new LinkedHashMap<>();
        for (Map<String, Object> vehicle : vehicles) {
            byVehicle.put(((Number) vehicle.get("id")).longValue(), vehicle);
            vehicle.put("rental_days", 0.0);
            vehicle.put("available_days", (double) periodDays);
        }

        double rentalDays = 0;
        for (Map<String, Object> booking : jdbc.queryForList("""
                SELECT b.vehicle_id, COALESCE(b.picked_up_at, b.pickup_date) AS pickup_date,
                       COALESCE(b.returned_at, CASE WHEN UPPER(b.status) IN ('ACTIVE','IN_PROGRESS')
                         THEN LOCALTIMESTAMP ELSE b.return_date END) AS return_date
                FROM bookings b JOIN vehicles v ON v.id = b.vehicle_id
                JOIN users vendor ON vendor.id = v.vendor_id
                WHERE v.approval_status = 'APPROVED' AND v.availability_status = 'AVAILABLE'
                  AND COALESCE(v.operational_status, 'AVAILABLE') <> 'INACTIVE'
                  AND vendor.role = 'VENDOR' AND vendor.is_active = TRUE
                  AND vendor.approval_status = 'APPROVED'
                  AND UPPER(b.status) IN ('ACTIVE','IN_PROGRESS','COMPLETED','RETURNED')
                  AND COALESCE(b.returned_at, CASE WHEN UPPER(b.status) IN ('ACTIVE','IN_PROGRESS')
                         THEN LOCALTIMESTAMP ELSE b.return_date END) > ?
                  AND COALESCE(b.picked_up_at, b.pickup_date) < ?
                """, rangeStart, rangeEnd)) {
            long vehicleId = ((Number) booking.get("vehicle_id")).longValue();
            Map<String, Object> vehicle = byVehicle.get(vehicleId);
            if (vehicle == null) continue;
            LocalDateTime pickup = toLocalDateTime(booking.get("pickup_date"));
            LocalDateTime returned = toLocalDateTime(booking.get("return_date"));
            LocalDateTime clippedStart = pickup.isAfter(rangeStart) ? pickup : rangeStart;
            LocalDateTime clippedEnd = returned.isBefore(rangeEnd) ? returned : rangeEnd;
            if (clippedEnd.isAfter(clippedStart)) {
                double days = ChronoUnit.SECONDS.between(clippedStart, clippedEnd) / 86400.0;
                vehicle.put("rental_days", (double) vehicle.get("rental_days") + days);
                rentalDays += days;
            }
        }

        double downtimeDays = 0;
        for (Map<String, Object> record : jdbc.queryForList("""
                SELECT vehicle_id, scheduled_at, completed_at, status
                FROM fleet_maintenance_records
                WHERE fleet_manager_id = ? AND status IN ('IN_PROGRESS','COMPLETED')
                  AND scheduled_at < ? AND COALESCE(completed_at, LOCALTIMESTAMP) > ?
                """, managerId, rangeEnd, rangeStart)) {
            long vehicleId = ((Number) record.get("vehicle_id")).longValue();
            Map<String, Object> vehicle = byVehicle.get(vehicleId);
            if (vehicle == null) continue;
            LocalDateTime scheduled = toLocalDateTime(record.get("scheduled_at"));
            Object completedValue = record.get("completed_at");
            LocalDateTime completed = completedValue == null
                    ? LocalDateTime.now() : toLocalDateTime(completedValue);
            LocalDateTime clippedStart = scheduled.isAfter(rangeStart) ? scheduled : rangeStart;
            LocalDateTime clippedEnd = completed.isBefore(rangeEnd) ? completed : rangeEnd;
            if (clippedEnd.isAfter(clippedStart)) {
                double days = ChronoUnit.SECONDS.between(clippedStart, clippedEnd) / 86400.0;
                vehicle.put("available_days", Math.max(0, (double) vehicle.get("available_days") - days));
                downtimeDays += days;
            }
        }
        double availableDays = Math.max(0, vehicles.size() * (double) periodDays - downtimeDays);
        double utilizationPercent = availableDays == 0 ? 0 : rentalDays / availableDays * 100;
        List<Map<String, Object>> categories = aggregateUtilization(vehicles);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("from", start);
        result.put("to", end);
        result.put("total_vehicles", vehicles.size());
        result.put("available_vehicles", countOperational("AVAILABLE"));
        result.put("vehicles_on_rent", countOnRent());
        result.put("vehicles_under_maintenance", countUnderMaintenance());
        result.put("total_rental_days", round(rentalDays));
        result.put("total_available_days", round(availableDays));
        result.put("utilization_percent", round(utilizationPercent));
        result.put("vehicles", vehicles);
        result.put("categories", categories);
        long totalAssigned = vehicles.size();
        result.put("total_assigned", totalAssigned);
        result.put("available_percent", totalAssigned == 0 ? 0 :
                round(countForStatus(availabilityBreakdown(), "AVAILABLE") * 100.0 / totalAssigned));
        result.put("average_downtime", totalAssigned == 0 ? 0 : round(downtimeDays / totalAssigned));
        result.putAll(jdbc.queryForMap("""
                SELECT
                  (SELECT COUNT(*) FROM bookings b JOIN vehicles v ON v.id = b.vehicle_id
                   JOIN users vendor ON vendor.id = v.vendor_id
                   WHERE v.approval_status = 'APPROVED' AND v.availability_status = 'AVAILABLE'
                     AND COALESCE(v.operational_status, 'AVAILABLE') <> 'INACTIVE'
                     AND vendor.role = 'VENDOR' AND vendor.is_active = TRUE
                     AND vendor.approval_status = 'APPROVED'
                     AND UPPER(b.status) IN ('RETURNED','COMPLETED')
                     AND COALESCE(b.returned_at, b.return_date) >= ? AND COALESCE(b.returned_at, b.return_date) < ?) AS completed_rentals,
                  (SELECT COALESCE(SUM(m.actual_cost), 0) FROM fleet_maintenance_records m
                   WHERE m.fleet_manager_id = ? AND m.status = 'COMPLETED'
                     AND m.completed_at >= ? AND m.completed_at < ?) AS maintenance_expenses,
                  (SELECT COUNT(*) FROM fleet_vehicle_assignments a
                   WHERE a.fleet_manager_id = ? AND a.booking_id IS NOT NULL AND a.created_at >= ? AND a.created_at < ?) AS driver_assignments
                """, rangeStart, rangeEnd, managerId, rangeStart, rangeEnd,
                managerId, rangeStart, rangeEnd));
        result.put("bookingTrend", jdbc.queryForList("""
                SELECT TO_CHAR(DATE_TRUNC('month', b.pickup_date), 'YYYY-MM') AS month, COUNT(*) AS count
                FROM bookings b JOIN vehicles v ON v.id = b.vehicle_id
                JOIN users vendor ON vendor.id = v.vendor_id
                WHERE v.approval_status = 'APPROVED' AND v.availability_status = 'AVAILABLE'
                  AND COALESCE(v.operational_status, 'AVAILABLE') <> 'INACTIVE'
                  AND vendor.role = 'VENDOR' AND vendor.is_active = TRUE
                  AND vendor.approval_status = 'APPROVED'
                  AND b.pickup_date >= ? AND b.pickup_date < ?
                  AND UPPER(b.status) IN ('CONFIRMED','ACTIVE','IN_PROGRESS','COMPLETED','RETURNED')
                GROUP BY DATE_TRUNC('month', b.pickup_date) ORDER BY DATE_TRUNC('month', b.pickup_date)
                """, rangeStart, rangeEnd));
        result.put("maintenanceTrend", jdbc.queryForList("""
                SELECT TO_CHAR(DATE_TRUNC('month', m.completed_at), 'YYYY-MM') AS month,
                       COALESCE(SUM(m.actual_cost), 0) AS count
                FROM fleet_maintenance_records m
                WHERE m.fleet_manager_id = ? AND m.status = 'COMPLETED'
                  AND m.completed_at >= ? AND m.completed_at < ?
                GROUP BY DATE_TRUNC('month', m.completed_at) ORDER BY DATE_TRUNC('month', m.completed_at)
                """, managerId, rangeStart, rangeEnd));
        result.put("calculation", "Recorded rental time divided by scoped operational vehicle-days after maintenance downtime.");
        return result;
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> report(String email, String type, LocalDate from, LocalDate to) {
        long managerId = requireManager(email).getId();
        String report = type == null ? "" : type.trim().toLowerCase(Locale.ROOT);
        LocalDate start = from == null ? LocalDate.now().minusMonths(1) : from;
        LocalDate end = to == null ? LocalDate.now() : to;
        if (end.isBefore(start) || ChronoUnit.DAYS.between(start, end) > 366) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Select a date range of at most 367 days");
        }
        LocalDateTime fromTime = start.atStartOfDay();
        LocalDateTime toTime = end.plusDays(1).atStartOfDay();
        return switch (report) {
            case "fleet-summary" -> vehicles(email, "", "");
            case "assignments", "driver-assignments" -> jdbc.queryForList("""
                    SELECT a.id, v.title AS vehicle_name, d.full_name AS driver_name,
                           a.start_at, a.end_at, a.location, a.purpose, a.status
                    FROM fleet_vehicle_assignments a
                    JOIN vehicles v ON v.id = a.vehicle_id JOIN users d ON d.id = a.driver_id
                    WHERE a.fleet_manager_id = ? AND a.start_at >= ? AND a.start_at < ?
                    ORDER BY a.start_at DESC
                    """, managerId, fromTime, toTime);
            case "maintenance", "operational-cost" -> jdbc.queryForList("""
                    SELECT m.id, v.title AS vehicle_name, m.maintenance_type, m.scheduled_at,
                           m.completed_at, m.service_provider, m.estimated_cost, m.actual_cost,
                           m.description, m.status
                    FROM fleet_maintenance_records m JOIN vehicles v ON v.id = m.vehicle_id
                    WHERE m.fleet_manager_id = ? AND m.scheduled_at >= ? AND m.scheduled_at < ?
                    ORDER BY m.scheduled_at DESC
                    """, managerId, fromTime, toTime);
            case "active-rentals" -> rentals(managerId, 500, false);
            case "utilization" -> List.of(utilization(email, start, end));
            default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown report type");
        };
    }

    @Transactional(readOnly = true)
    public Map<String, Object> notifications(String email) {
        long managerId = requireManager(email).getId();
        List<Map<String, Object>> items = jdbc.queryForList("""
                SELECT id, notification_type, title, message, is_read, created_at
                FROM fleet_manager_notifications WHERE user_id = ?
                ORDER BY created_at DESC LIMIT 200
                """, managerId);
        Long unread = jdbc.queryForObject("""
                SELECT COUNT(*) FROM fleet_manager_notifications WHERE user_id = ? AND is_read = FALSE
                """, Long.class, managerId);
        return Map.of("items", items, "unread", unread == null ? 0 : unread);
    }

    @Transactional
    public void markNotificationRead(String email, long id) {
        long managerId = requireManager(email).getId();
        if (jdbc.update("""
                UPDATE fleet_manager_notifications SET is_read = TRUE WHERE id = ? AND user_id = ?
                """, id, managerId) == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Notification not found");
        }
    }

    @Transactional
    public void markAllNotificationsRead(String email) {
        long managerId = requireManager(email).getId();
        jdbc.update("UPDATE fleet_manager_notifications SET is_read = TRUE WHERE user_id = ?", managerId);
    }

    @Transactional(readOnly = true)
    public Map<String, Object> profile(String email) {
        User user = requireManager(email);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", user.getId());
        result.put("fullName", user.getFullName());
        result.put("email", user.getEmail());
        result.put("phone", user.getPhone());
        result.put("role", user.getRole().name());
        result.put("status", user.getApprovalStatus());
        result.put("active", user.isActive());
        result.put("createdAt", jdbc.queryForObject("SELECT created_at FROM users WHERE id = ?", LocalDateTime.class, user.getId()));
        return result;
    }

    @Transactional
    public Map<String, Object> updateProfile(String email, FleetProfileRequest request) {
        User user = requireManager(email);
        String name = request.fullName().trim().replaceAll("\\s+", " ");
        String[] parts = name.split("\\s+", 2);
        user.setFullName(name);
        user.setFirstName(parts[0]);
        user.setLastName(parts.length > 1 ? parts[1] : "");
        user.setPhone(blankToNull(request.phone()));
        users.save(user);
        return profile(email);
    }

    @Transactional
    public void changePassword(String email, FleetPasswordChangeRequest request) {
        User user = requireManager(email);
        if (!passwordEncoder.matches(request.currentPassword(), user.getPassword())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Current password is incorrect");
        }
        if (passwordEncoder.matches(request.newPassword(), user.getPassword())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "New password must be different from the current password");
        }
        user.setPassword(passwordEncoder.encode(request.newPassword()));
        users.save(user);
    }

    @Transactional(readOnly = true)
    public Map<String, Object> preferences(String email) {
        long managerId = requireManager(email).getId();
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT email_notifications, compact_tables FROM fleet_manager_preferences WHERE user_id = ?
                """, managerId);
        if (rows.isEmpty()) return Map.of("email_notifications", true, "compact_tables", false);
        return rows.get(0);
    }

    @Transactional
    public Map<String, Object> updatePreferences(String email, FleetPreferencesRequest request) {
        long managerId = requireManager(email).getId();
        int updated = jdbc.update("""
                UPDATE fleet_manager_preferences
                SET email_notifications = ?, compact_tables = ?, updated_at = CURRENT_TIMESTAMP
                WHERE user_id = ?
                """, request.emailNotifications(), request.compactTables(), managerId);
        if (updated == 0) {
            jdbc.update("""
                    INSERT INTO fleet_manager_preferences (user_id, email_notifications, compact_tables)
                    VALUES (?, ?, ?)
                    """, managerId, request.emailNotifications(), request.compactTables());
        }
        return preferences(email);
    }

    private List<Map<String, Object>> assignments(long managerId, String status, int limit) {
        String normalized = status == null ? "" : status.trim().toUpperCase(Locale.ROOT);
        return jdbc.queryForList("""
                SELECT a.id, a.booking_id, a.vehicle_id, v.title AS vehicle_name, v.registration_number,
                       a.driver_id, d.full_name AS driver_name, a.start_at, a.end_at,
                       a.location, a.purpose, a.notes, a.status, a.created_at
                FROM fleet_vehicle_assignments a
                JOIN vehicles v ON v.id = a.vehicle_id JOIN users d ON d.id = a.driver_id
                WHERE a.fleet_manager_id = ? AND (? = '' OR a.status = ?)
                ORDER BY a.start_at DESC LIMIT ?
                """, managerId, normalized, normalized, Math.max(1, Math.min(limit, 500)));
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> rentalHistory(String email, int limit) {
        return rentals(requireManager(email).getId(), limit, true);
    }

    private List<Map<String, Object>> rentals(long managerId, int limit, boolean history) {
        return jdbc.queryForList("""
                SELECT b.id AS booking_id, b.vehicle_id, v.title AS vehicle_name,
                       v.registration_number, b.customer_id, c.full_name AS customer_name, c.phone AS customer_phone,
                       COALESCE(b.picked_up_at, b.pickup_date) AS rental_start_date, b.return_date AS expected_return_date,
                       b.returned_at, (UPPER(b.status) IN ('ACTIVE','IN_PROGRESS') AND b.return_date < LOCALTIMESTAMP) AS overdue,
                       b.pickup_location, b.return_location, b.status AS rental_status,
                       (SELECT d.full_name FROM fleet_vehicle_assignments a JOIN users d ON d.id = a.driver_id
                        WHERE a.vehicle_id = v.id AND a.booking_id = b.id
                          AND a.status IN ('ACCEPTED','ASSIGNED','IN_PROGRESS')
                        ORDER BY a.start_at DESC LIMIT 1) AS driver_name,
                       (SELECT a.id FROM fleet_vehicle_assignments a
                        WHERE a.vehicle_id = v.id AND a.booking_id = b.id
                          AND a.status IN ('ACCEPTED','ASSIGNED','IN_PROGRESS')
                        ORDER BY a.start_at DESC LIMIT 1) AS assignment_id
                FROM bookings b JOIN vehicles v ON v.id = b.vehicle_id
                JOIN users vendor ON vendor.id = v.vendor_id AND vendor.role = 'VENDOR'
                  AND vendor.is_active = TRUE AND vendor.approval_status = 'APPROVED'
                LEFT JOIN users c ON c.id = b.customer_id
                WHERE v.approval_status = 'APPROVED' AND v.operational_status <> 'INACTIVE'
                  AND (CASE WHEN ? THEN UPPER(b.status) IN ('COMPLETED','RETURNED')
                            ELSE UPPER(b.status) IN ('ACTIVE','IN_PROGRESS') END)
                ORDER BY CASE WHEN ? THEN b.return_date END DESC, b.return_date LIMIT ?
                """, history, history, Math.max(1, Math.min(limit, 500)));
    }

    private List<Map<String, Object>> maintenance(long managerId, String status, int limit) {
        String normalized = status == null ? "" : status.trim().toUpperCase(Locale.ROOT);
        return jdbc.queryForList("""
                SELECT m.id, m.vehicle_id, v.title AS vehicle_name, v.registration_number,
                       m.maintenance_type, m.description, m.scheduled_at, m.completed_at,
                       m.service_provider, m.estimated_cost, m.actual_cost, m.priority,
                       m.status, m.notes, m.created_at
                FROM fleet_maintenance_records m JOIN vehicles v ON v.id = m.vehicle_id
                WHERE m.fleet_manager_id = ? AND (? = '' OR m.status = ?)
                ORDER BY m.scheduled_at DESC LIMIT ?
                """, managerId, normalized, normalized, Math.max(1, Math.min(limit, 500)));
    }

    private Map<String, Object> assignmentById(long managerId, long id) {
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT a.id, a.booking_id, a.vehicle_id, v.title AS vehicle_name, v.registration_number,
                       a.driver_id, d.full_name AS driver_name, a.start_at, a.end_at,
                       a.location, a.purpose, a.notes, a.status, a.created_at
                FROM fleet_vehicle_assignments a
                JOIN vehicles v ON v.id = a.vehicle_id JOIN users d ON d.id = a.driver_id
                WHERE a.id = ? AND a.fleet_manager_id = ?
                """, id, managerId);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Assignment is outside your fleet");
        return rows.get(0);
    }

    private Map<String, Object> maintenanceById(long managerId, long id) {
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT m.id, m.vehicle_id, v.title AS vehicle_name, v.registration_number,
                       m.maintenance_type, m.description, m.scheduled_at, m.completed_at,
                       m.service_provider, m.estimated_cost, m.actual_cost, m.priority,
                       m.status, m.notes, m.created_at
                FROM fleet_maintenance_records m JOIN vehicles v ON v.id = m.vehicle_id
                WHERE m.id = ? AND m.fleet_manager_id = ?
                """, id, managerId);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Maintenance record not found");
        return rows.get(0);
    }

    private Map<String, Object> maintenanceRequestById(long managerId, long id) {
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT r.id, r.vehicle_id, v.title AS vehicle_name, v.registration_number,
                       reporter.full_name AS reported_by, r.description, r.priority, r.status,
                       r.notes, r.created_at, r.updated_at
                FROM fleet_maintenance_requests r JOIN vehicles v ON v.id = r.vehicle_id
                JOIN users reporter ON reporter.id = r.reported_by
                WHERE r.id = ? AND r.fleet_manager_id = ?
                """, id, managerId);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        return rows.get(0);
    }

    private void ensureVehicleEligible(long vehicleId) {
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT v.approval_status, v.availability_status, v.operational_status,
                       vendor.is_active AS vendor_active, vendor.approval_status AS vendor_approval
                FROM vehicles v JOIN users vendor ON vendor.id = v.vendor_id
                WHERE v.id = ? AND vendor.role = 'VENDOR'
                """, vehicleId);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Vehicle not found");
        Map<String, Object> vehicle = rows.get(0);
        if (!"APPROVED".equalsIgnoreCase(String.valueOf(vehicle.get("approval_status")))
                || !"AVAILABLE".equalsIgnoreCase(String.valueOf(vehicle.get("availability_status")))
                || !Boolean.TRUE.equals(vehicle.get("vendor_active"))
                || !"APPROVED".equalsIgnoreCase(String.valueOf(vehicle.get("vendor_approval")))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Only approved, vendor-available vehicles can be assigned");
        }
        if (Set.of("INACTIVE", "UNDER_MAINTENANCE")
                .contains(String.valueOf(vehicle.get("operational_status")).toUpperCase(Locale.ROOT))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Vehicle is not operationally available");
        }
        Integer maintenanceCount = jdbc.queryForObject("""
                SELECT COUNT(*) FROM fleet_maintenance_records
                WHERE vehicle_id = ? AND status IN ('SCHEDULED','IN_PROGRESS')
                """, Integer.class, vehicleId);
        if (maintenanceCount != null && maintenanceCount > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Vehicle has unresolved maintenance");
        }
    }

    private void ensureVehicleEligibleForManualAvailability(long vehicleId) {
        Integer available = jdbc.queryForObject("""
                SELECT COUNT(*) FROM vehicles v JOIN users vendor ON vendor.id = v.vendor_id
                WHERE v.id = ? AND v.approval_status = 'APPROVED'
                  AND v.availability_status = 'AVAILABLE' AND vendor.role = 'VENDOR'
                  AND vendor.is_active = TRUE AND vendor.approval_status = 'APPROVED'
                """, Integer.class, vehicleId);
        if (available == null || available == 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Only approved, vendor-available vehicles can be marked available");
        }
        ensureNoActiveRental(vehicleId);
        Integer assignments = jdbc.queryForObject("""
                SELECT COUNT(*) FROM fleet_vehicle_assignments
                WHERE vehicle_id = ? AND booking_id IS NULL AND status IN ('PENDING','ASSIGNED','IN_PROGRESS')
                """, Integer.class, vehicleId);
        Integer maintenance = jdbc.queryForObject("""
                SELECT COUNT(*) FROM fleet_maintenance_records
                WHERE vehicle_id = ? AND status IN ('SCHEDULED','IN_PROGRESS')
                """, Integer.class, vehicleId);
        if ((assignments != null && assignments > 0) || (maintenance != null && maintenance > 0)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Vehicle has an active assignment or unresolved maintenance");
        }
    }

    private void ensureNoActiveRental(long vehicleId) {
        Integer count = jdbc.queryForObject("""
                SELECT COUNT(*) FROM bookings
                WHERE vehicle_id = ? AND UPPER(status) IN ('PENDING','CONFIRMED','ACTIVE','IN_PROGRESS')
                  AND return_date > CURRENT_TIMESTAMP
                """, Integer.class, vehicleId);
        if (count != null && count > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Vehicle has a current or future booking");
        }
    }

    private void ensureAssignmentWindowAvailable(long vehicleId, long driverId, LocalDateTime start,
                                                 LocalDateTime end, Long excludedId) {
        List<Object> args = new ArrayList<>();
        String rangeCondition;
        if (end == null) {
            rangeCondition = "(start_at >= ? OR end_at IS NULL OR end_at > ?)";
            args.add(start);
            args.add(start);
        } else {
            rangeCondition = "(start_at < ? AND (end_at IS NULL OR end_at > ?))";
            args.add(end);
            args.add(start);
        }
        String excludedClause = excludedId == null ? "" : " AND id <> ?";
        String sql = """
                SELECT COUNT(*) FROM fleet_vehicle_assignments a
                WHERE %s AND %s AND (a.booking_id IS NULL OR EXISTS (
                    SELECT 1 FROM bookings b WHERE b.id = a.booking_id
                      AND UPPER(b.status) IN ('CONFIRMED','ACTIVE','IN_PROGRESS')
                ))
                """
                .formatted(rangeCondition, "status IN ('REQUESTED','PENDING','ACCEPTED','ASSIGNED','IN_PROGRESS')");
        Integer vehicleConflicts = jdbc.queryForObject(
                sql + " AND vehicle_id = ?" + excludedClause, Integer.class,
                append(args, vehicleId, excludedId));
        Integer driverConflicts = jdbc.queryForObject(
                sql + " AND driver_id = ?" + excludedClause, Integer.class,
                append(args, driverId, excludedId));
        if ((vehicleConflicts != null && vehicleConflicts > 0)
                || (driverConflicts != null && driverConflicts > 0)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Vehicle or driver already has an overlapping assignment");
        }
        String bookingRange = end == null
                ? "pickup_date >= ? OR return_date IS NULL OR return_date > ?"
                : "pickup_date < ? AND return_date > ?";
        String bookingSql = "SELECT COUNT(*) FROM bookings WHERE vehicle_id = ? "
                + "AND UPPER(status) IN ('PENDING','CONFIRMED','ACTIVE','IN_PROGRESS') AND (" + bookingRange + ")";
        Object[] bookingArgs = end == null
                ? new Object[]{vehicleId, start, start} : new Object[]{vehicleId, end, start};
        Integer bookingConflicts = jdbc.queryForObject(bookingSql, Integer.class, bookingArgs);
        if (bookingConflicts != null && bookingConflicts > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Vehicle has a booking in this time range");
        }
    }

    private static Object[] append(List<Object> rangeArgs, long resourceId, Long excludedId) {
        List<Object> args = new ArrayList<>(rangeArgs);
        args.add(resourceId);
        if (excludedId != null) args.add(excludedId);
        return args.toArray();
    }

    private Long insertAndReturnId(String sql, Object... values) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            var statement = connection.prepareStatement(sql, new String[] {"id"});
            for (int index = 0; index < values.length; index++) {
                statement.setObject(index + 1, values[index]);
            }
            return statement;
        }, keyHolder);
        Number key = keyHolder.getKey();
        if (key == null) throw new IllegalStateException("Fleet operation insert did not return an ID");
        return key.longValue();
    }

    private void requireApprovedVehicle(long vehicleId) {
        Integer count = jdbc.queryForObject("""
                SELECT COUNT(*) FROM vehicles v
                JOIN users vendor ON vendor.id = v.vendor_id
                WHERE v.id = ? AND v.approval_status = 'APPROVED'
                  AND COALESCE(v.operational_status, 'AVAILABLE') <> 'INACTIVE'
                  AND vendor.role = 'VENDOR' AND vendor.is_active = TRUE
                  AND vendor.approval_status = 'APPROVED'
                """, Integer.class, vehicleId);
        if (count == null || count == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Vehicle is not in the approved active fleet");
        }
    }

    private void requireApprovedDriver(long driverId) {
        Integer count = jdbc.queryForObject("""
                SELECT COUNT(*) FROM users d
                JOIN driver_applications application ON application.user_id = d.id
                WHERE d.id = ? AND d.role = 'DRIVER' AND d.is_active = TRUE
                  AND UPPER(COALESCE(d.approval_status, 'PENDING')) = 'APPROVED'
                """, Integer.class, driverId);
        if (count == null || count == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Driver is not in the approved active pool");
        }
    }

    private void requireDriverVisibleToManager(long managerId, long driverId) {
        if (jdbc.queryForList("SELECT driver.id " + DRIVER_CATALOG_FROM + " AND driver.id = ?",
                Long.class, managerId, driverId).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Driver not found in your eligible pool");
        }
    }

    private void requireDriverQualifiedForVehicle(long driverId, long vehicleId, LocalDate licenseValidThrough) {
        Boolean eligible = jdbc.queryForObject("""
                SELECT EXISTS (
                    SELECT 1 FROM users driver
                    JOIN driver_applications application ON application.user_id = driver.id
                    JOIN vehicles vehicle ON vehicle.id = ?
                    WHERE driver.id = ? AND driver.role = 'DRIVER' AND driver.is_active = TRUE
                      AND UPPER(COALESCE(driver.approval_status, 'PENDING')) = 'APPROVED'
                      AND application.license_expiry_date >= ?
                      AND NULLIF(TRIM(vehicle.category), '') IS NOT NULL
                      AND POSITION(LOWER(CONCAT(',', REPLACE(TRIM(vehicle.category), ' ', ''), ','))
                          IN LOWER(CONCAT(',', REPLACE(application.vehicle_categories, ' ', ''), ','))) > 0
                )
                """, Boolean.class, vehicleId, driverId, licenseValidThrough);
        if (!Boolean.TRUE.equals(eligible)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Driver does not have a valid licence for this vehicle category and assignment period");
        }
    }

    private User requireManager(String email) {
        return users.findByEmail(email.toLowerCase(Locale.ROOT))
                .filter(user -> user.getRole() == RoleName.FLEET_MANAGER && user.isActive()
                        && "ACTIVE".equalsIgnoreCase(user.getApprovalStatus()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN));
    }

    private void refreshOperationalStatus(long vehicleId) {
        Integer activeRentals = jdbc.queryForObject("""
                SELECT COUNT(*) FROM bookings WHERE vehicle_id = ?
                  AND UPPER(status) IN ('ACTIVE','IN_PROGRESS')
                """, Integer.class, vehicleId);
        Integer openMaintenance = jdbc.queryForObject("""
                SELECT COUNT(*) FROM fleet_maintenance_records
                WHERE vehicle_id = ? AND status IN ('SCHEDULED','IN_PROGRESS')
                """, Integer.class, vehicleId);
        Integer activeAssignments = jdbc.queryForObject("""
                SELECT COUNT(*) FROM fleet_vehicle_assignments
                WHERE vehicle_id = ? AND booking_id IS NULL AND status IN ('PENDING','ASSIGNED','IN_PROGRESS')
                """, Integer.class, vehicleId);
        String nextStatus = activeRentals != null && activeRentals > 0 ? "ON_RENT"
                : openMaintenance != null && openMaintenance > 0 ? "UNDER_MAINTENANCE"
                : activeAssignments != null && activeAssignments > 0 ? "ASSIGNED" : "AVAILABLE";
        jdbc.update("""
                UPDATE vehicles SET operational_status =
                    CASE WHEN approval_status = 'APPROVED' AND availability_status = 'AVAILABLE'
                         THEN ? ELSE 'INACTIVE' END
                WHERE id = ?
                """, nextStatus, vehicleId);
    }

    private void notify(long managerId, String type, String title, String message) {
        jdbc.update("""
                INSERT INTO fleet_manager_notifications (user_id, notification_type, title, message)
                VALUES (?, ?, ?, ?)
                """, managerId, type, title, message);
    }

    private List<Map<String, Object>> dashboardConfirmedBookings(long managerId) {
        return jdbc.queryForList("""
                SELECT b.id AS booking_id, b.vehicle_id, b.customer_id, c.full_name AS customer_name,
                       c.email AS customer_email, c.phone AS customer_phone,
                       v.title AS vehicle_name, v.registration_number, v.category,
                       b.booking_type, b.pickup_date, b.return_date, b.pickup_location,
                       b.status AS booking_status, a.id AS assignment_id, a.driver_id,
                       d.full_name AS driver_name, d.phone AS driver_phone,
                       CASE WHEN a.status IN ('REQUESTED','PENDING') THEN 'PENDING_DRIVER_RESPONSE'
                            WHEN a.status = 'REJECTED' THEN 'REJECTED'
                            WHEN a.status IN ('ACCEPTED','ASSIGNED','IN_PROGRESS') THEN 'ACCEPTED'
                            ELSE 'NOT_ASSIGNED' END AS assignment_status
                FROM bookings b
                JOIN vehicles v ON v.id = b.vehicle_id
                JOIN users vendor ON vendor.id = v.vendor_id AND vendor.role = 'VENDOR'
                  AND vendor.is_active = TRUE AND vendor.approval_status = 'APPROVED'
                LEFT JOIN users c ON c.id = b.customer_id
                LEFT JOIN fleet_vehicle_assignments a ON a.id = (
                    SELECT latest.id FROM fleet_vehicle_assignments latest
                    WHERE latest.booking_id = b.id
                      AND latest.status IN ('REQUESTED','PENDING','REJECTED','ACCEPTED','ASSIGNED','IN_PROGRESS')
                    ORDER BY latest.created_at DESC, latest.id DESC LIMIT 1
                )
                LEFT JOIN users d ON d.id = a.driver_id
                WHERE EXISTS (SELECT 1 FROM fleet_manager_vehicle_access scope WHERE scope.vehicle_id = v.id AND scope.fleet_manager_id = ?)
                  AND v.approval_status = 'APPROVED'
                  AND COALESCE(v.operational_status, 'AVAILABLE') <> 'INACTIVE'
                  AND UPPER(b.status) = 'CONFIRMED'
                ORDER BY b.pickup_date, b.id
                """, managerId).stream().map(FleetManagerOperationsService::lowercaseKeys).toList();
    }

    private List<Map<String, Object>> dashboardRecentAssignments(long managerId) {
        return jdbc.queryForList("""
                SELECT a.id, a.booking_id, b.status AS booking_status,
                       c.full_name AS customer_name, v.title AS vehicle_name, v.registration_number,
                       d.full_name AS driver_name, d.phone AS driver_phone,
                       a.start_at, a.end_at, a.status, a.created_at
                FROM fleet_vehicle_assignments a
                JOIN vehicles v ON v.id = a.vehicle_id
                JOIN users d ON d.id = a.driver_id
                LEFT JOIN bookings b ON b.id = a.booking_id
                LEFT JOIN users c ON c.id = b.customer_id
                WHERE a.fleet_manager_id = ?
                ORDER BY a.created_at DESC, a.id DESC LIMIT 5
                """, managerId).stream().map(FleetManagerOperationsService::lowercaseKeys).toList();
    }

    private List<Map<String, Object>> dashboardUpcomingMaintenance(long managerId) {
        return jdbc.queryForList("""
                SELECT m.id, m.vehicle_id, v.title AS vehicle_name, v.registration_number,
                       m.maintenance_type, m.description, m.scheduled_at, m.status,
                       m.priority, m.service_provider
                FROM fleet_maintenance_records m
                JOIN vehicles v ON v.id = m.vehicle_id
                WHERE m.fleet_manager_id = ? AND m.status = 'SCHEDULED'
                  AND m.scheduled_at >= CURRENT_TIMESTAMP
                ORDER BY m.scheduled_at, m.id LIMIT 5
                """, managerId).stream().map(FleetManagerOperationsService::lowercaseKeys).toList();
    }

    private List<Map<String, Object>> dashboardRentals(long managerId, boolean upcomingReturns) {
        String returnFilter = upcomingReturns ? " AND b.return_date > CURRENT_TIMESTAMP " : " ";
        return jdbc.queryForList("""
                SELECT b.id AS booking_id, b.vehicle_id, b.customer_id,
                       c.full_name AS customer_name, c.email AS customer_email, c.phone AS customer_phone,
                       v.title AS vehicle_name, v.registration_number,
                       b.pickup_date, b.return_date AS expected_return_date, b.pickup_location,
                       b.status AS rental_status, a.driver_id, d.full_name AS driver_name,
                       d.phone AS driver_phone, COALESCE(a.status, 'UNASSIGNED') AS assignment_status
                FROM bookings b
                JOIN vehicles v ON v.id = b.vehicle_id
                LEFT JOIN users c ON c.id = b.customer_id
                LEFT JOIN fleet_vehicle_assignments a ON a.id = (
                    SELECT latest.id FROM fleet_vehicle_assignments latest
                    WHERE latest.booking_id = b.id AND latest.status IN ('ACCEPTED','ASSIGNED','IN_PROGRESS')
                    ORDER BY latest.start_at DESC, latest.id DESC LIMIT 1
                )
                LEFT JOIN users d ON d.id = a.driver_id
                JOIN users vendor ON vendor.id = v.vendor_id AND vendor.role = 'VENDOR'
                  AND vendor.is_active = TRUE AND vendor.approval_status = 'APPROVED'
                WHERE EXISTS (SELECT 1 FROM fleet_manager_vehicle_access scope WHERE scope.vehicle_id = v.id AND scope.fleet_manager_id = ?)
                  AND v.approval_status = 'APPROVED'
                  AND COALESCE(v.operational_status, 'AVAILABLE') <> 'INACTIVE'
                  AND UPPER(b.status) IN ('ACTIVE','IN_PROGRESS')
                """ + returnFilter + """
                ORDER BY b.return_date, b.id LIMIT 5
                """, managerId).stream().map(FleetManagerOperationsService::lowercaseKeys).toList();
    }

    private List<Map<String, Object>> dashboardMonthlyRentalOperations(long managerId) {
        return jdbc.queryForList("""
                SELECT TO_CHAR(DATE_TRUNC('month', b.pickup_date), 'YYYY-MM') AS rental_month,
                       COUNT(*) AS rental_count
                FROM bookings b JOIN vehicles v ON v.id = b.vehicle_id
                JOIN users vendor ON vendor.id = v.vendor_id
                WHERE EXISTS (SELECT 1 FROM fleet_manager_vehicle_access scope WHERE scope.vehicle_id = v.id AND scope.fleet_manager_id = ?)
                  AND b.pickup_date >= ?
                  AND v.approval_status = 'APPROVED'
                  AND COALESCE(v.operational_status, 'AVAILABLE') <> 'INACTIVE'
                  AND vendor.role = 'VENDOR' AND vendor.is_active = TRUE
                  AND vendor.approval_status = 'APPROVED'
                  AND UPPER(b.status) IN ('CONFIRMED','ACTIVE','IN_PROGRESS','COMPLETED','RETURNED')
                GROUP BY TO_CHAR(DATE_TRUNC('month', b.pickup_date), 'YYYY-MM')
                ORDER BY TO_CHAR(DATE_TRUNC('month', b.pickup_date), 'YYYY-MM')
                """, managerId, LocalDate.now().withDayOfMonth(1).minusMonths(5).atStartOfDay())
                .stream().map(FleetManagerOperationsService::lowercaseKeys).toList();
    }

    private List<Map<String, Object>> dashboardAvailabilityBreakdown(long managerId) {
        return jdbc.queryForList("""
                SELECT operational_status AS status, COUNT(*) AS count
                FROM (
                  SELECT v.id,
                         CASE
                           WHEN EXISTS (SELECT 1 FROM bookings b WHERE b.vehicle_id = v.id
                             AND UPPER(b.status) IN ('ACTIVE','IN_PROGRESS'))
                             THEN 'ON_RENT'
                           WHEN EXISTS (SELECT 1 FROM fleet_maintenance_records m WHERE m.vehicle_id = v.id
                             AND (m.status = 'IN_PROGRESS' OR (m.status = 'SCHEDULED'
                               AND m.scheduled_at <= CURRENT_TIMESTAMP
                               AND (m.completed_at IS NULL OR m.completed_at > CURRENT_TIMESTAMP))))
                             THEN 'UNDER_MAINTENANCE'
                           WHEN EXISTS (SELECT 1 FROM bookings b WHERE b.vehicle_id = v.id
                             AND UPPER(b.status) IN ('PENDING','CONFIRMED')
                             AND b.pickup_date <= CURRENT_TIMESTAMP AND b.return_date > CURRENT_TIMESTAMP)
                             THEN 'BOOKED'
                           WHEN EXISTS (SELECT 1 FROM fleet_vehicle_assignments a WHERE a.vehicle_id = v.id
                             AND a.status IN ('PENDING','ASSIGNED','IN_PROGRESS')
                             AND a.start_at <= CURRENT_TIMESTAMP
                             AND (a.end_at IS NULL OR a.end_at > CURRENT_TIMESTAMP))
                             THEN 'ASSIGNED'
                           WHEN UPPER(COALESCE(v.approval_status, 'PENDING')) <> 'APPROVED'
                             OR UPPER(COALESCE(v.availability_status, 'UNAVAILABLE')) <> 'AVAILABLE'
                             OR UPPER(COALESCE(v.operational_status, 'AVAILABLE')) = 'INACTIVE'
                             THEN 'INACTIVE'
                           ELSE 'AVAILABLE'
                         END AS operational_status
                  FROM vehicles v JOIN users vendor ON vendor.id = v.vendor_id
                  WHERE EXISTS (SELECT 1 FROM fleet_manager_vehicle_access scope WHERE scope.vehicle_id = v.id AND scope.fleet_manager_id = ?)
                  AND v.approval_status = 'APPROVED'
                    AND COALESCE(v.operational_status, 'AVAILABLE') <> 'INACTIVE'
                    AND vendor.role = 'VENDOR' AND vendor.is_active = TRUE
                    AND vendor.approval_status = 'APPROVED'
                ) status_by_vehicle
                GROUP BY operational_status
                ORDER BY operational_status
                """, managerId).stream().map(FleetManagerOperationsService::lowercaseKeys).toList();
    }

    private long countForStatus(List<Map<String, Object>> breakdown, String status) {
        return breakdown.stream().filter(row -> status.equals(row.get("status")))
                .mapToLong(row -> ((Number) row.get("count")).longValue()).sum();
    }

    private List<Map<String, Object>> availabilityBreakdown() {
        return jdbc.queryForList("""
                SELECT status, COUNT(*) AS count FROM (
                  SELECT CASE
                    WHEN EXISTS (SELECT 1 FROM bookings b WHERE b.vehicle_id = v.id
                      AND UPPER(b.status) IN ('ACTIVE','IN_PROGRESS')) THEN 'ON_RENT'
                    WHEN EXISTS (SELECT 1 FROM fleet_maintenance_records m WHERE m.vehicle_id = v.id
                      AND (m.status = 'IN_PROGRESS' OR m.status = 'SCHEDULED' AND m.scheduled_at <= LOCALTIMESTAMP))
                      THEN 'UNDER_MAINTENANCE'
                    WHEN EXISTS (SELECT 1 FROM bookings b WHERE b.vehicle_id = v.id
                      AND UPPER(b.status) IN ('PENDING','CONFIRMED')
                      AND b.pickup_date <= LOCALTIMESTAMP AND b.return_date > LOCALTIMESTAMP) THEN 'BOOKED'
                    WHEN EXISTS (SELECT 1 FROM fleet_vehicle_assignments a WHERE a.vehicle_id = v.id
                      AND a.booking_id IS NULL AND a.status IN ('PENDING','ASSIGNED','IN_PROGRESS')
                      AND a.start_at <= LOCALTIMESTAMP AND (a.end_at IS NULL OR a.end_at > LOCALTIMESTAMP))
                      THEN 'ASSIGNED'
                    WHEN v.approval_status <> 'APPROVED' OR v.availability_status <> 'AVAILABLE'
                      OR v.operational_status = 'INACTIVE' THEN 'INACTIVE'
                    ELSE 'AVAILABLE' END AS status
                  FROM vehicles v JOIN users vendor ON vendor.id = v.vendor_id
                  WHERE v.approval_status = 'APPROVED'
                    AND COALESCE(v.operational_status, 'AVAILABLE') <> 'INACTIVE'
                    AND vendor.role = 'VENDOR' AND vendor.is_active = TRUE
                    AND vendor.approval_status = 'APPROVED'
                ) statuses GROUP BY status ORDER BY status
                """).stream().map(FleetManagerOperationsService::lowercaseKeys).toList();
    }

    private List<Map<String, Object>> maintenanceBreakdown(long managerId) {
        return jdbc.queryForList("""
                SELECT status, COUNT(*) AS count FROM fleet_maintenance_records
                WHERE fleet_manager_id = ? GROUP BY status ORDER BY status
                """, managerId);
    }

    private int countOperational(String status) {
        return (int) vehiclesForStatus(status);
    }

    private long vehiclesForStatus(String status) {
        return jdbc.queryForObject("""
                SELECT COUNT(*) FROM vehicles v JOIN users vendor ON vendor.id = v.vendor_id
                WHERE v.approval_status = 'APPROVED'
                  AND v.availability_status = 'AVAILABLE' AND v.operational_status = ?
                  AND vendor.role = 'VENDOR' AND vendor.is_active = TRUE
                  AND vendor.approval_status = 'APPROVED'
                  AND NOT EXISTS (SELECT 1 FROM fleet_maintenance_records m
                    WHERE m.vehicle_id = v.id AND m.status IN ('SCHEDULED','IN_PROGRESS'))
                  AND NOT EXISTS (SELECT 1 FROM fleet_vehicle_assignments x
                    WHERE x.vehicle_id = v.id AND x.status IN ('PENDING','ASSIGNED','IN_PROGRESS'))
                """, Long.class, status);
    }

    private int countOnRent() {
        Long count = jdbc.queryForObject("""
                SELECT COUNT(DISTINCT b.vehicle_id) FROM bookings b
                JOIN vehicles v ON v.id = b.vehicle_id
                JOIN users vendor ON vendor.id = v.vendor_id
                WHERE v.approval_status = 'APPROVED'
                  AND COALESCE(v.operational_status, 'AVAILABLE') <> 'INACTIVE'
                  AND vendor.role = 'VENDOR' AND vendor.is_active = TRUE
                  AND vendor.approval_status = 'APPROVED'
                  AND UPPER(b.status) IN ('ACTIVE','IN_PROGRESS')
                """, Long.class);
        return count == null ? 0 : count.intValue();
    }

    private int countUnderMaintenance() {
        Long count = jdbc.queryForObject("""
                SELECT COUNT(DISTINCT m.vehicle_id) FROM fleet_maintenance_records m
                JOIN vehicles v ON v.id = m.vehicle_id
                JOIN users vendor ON vendor.id = v.vendor_id
                WHERE v.approval_status = 'APPROVED' AND vendor.role = 'VENDOR'
                  AND vendor.is_active = TRUE AND vendor.approval_status = 'APPROVED'
                  AND m.status IN ('SCHEDULED','IN_PROGRESS')
                """, Long.class);
        return count == null ? 0 : count.intValue();
    }

    private static List<Map<String, Object>> aggregateUtilization(List<Map<String, Object>> vehicles) {
        Map<String, double[]> sums = new LinkedHashMap<>();
        for (Map<String, Object> vehicle : vehicles) {
            String category = String.valueOf(vehicle.getOrDefault("category", "Uncategorized"));
            double[] values = sums.computeIfAbsent(category, ignored -> new double[2]);
            values[0] += (double) vehicle.get("rental_days");
            values[1] += (double) vehicle.get("available_days");
        }
        List<Map<String, Object>> result = new ArrayList<>();
        sums.forEach((category, values) -> result.add(Map.of(
                "category", category,
                "rental_days", round(values[0]),
                "available_days", round(values[1]),
                "utilization_percent", round(values[1] == 0 ? 0 : values[0] / values[1] * 100))));
        return result;
    }

    private static LocalDateTime toLocalDateTime(Object value) {
        if (value instanceof LocalDateTime dateTime) return dateTime;
        if (value instanceof java.sql.Timestamp timestamp) return timestamp.toLocalDateTime();
        throw new IllegalStateException("Unexpected database timestamp type");
    }

    private static String normalizeMaintenanceType(String value) {
        return value.trim().replaceAll("[\\s-]+", "_").toUpperCase(Locale.ROOT);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static double round(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    private static Map<String, Object> lowercaseKeys(Map<String, Object> row) {
        Map<String, Object> normalized = new LinkedHashMap<>();
        row.forEach((key, value) -> normalized.put(key.toLowerCase(Locale.ROOT), value));
        return normalized;
    }
}
