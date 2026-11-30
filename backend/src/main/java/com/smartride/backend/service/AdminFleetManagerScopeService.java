package com.smartride.backend.service;

import com.smartride.backend.enums.RoleName;
import com.smartride.backend.repository.UserRepository;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@Service
public class AdminFleetManagerScopeService {
    private final JdbcTemplate jdbc;
    private final UserRepository users;

    public AdminFleetManagerScopeService(JdbcTemplate jdbc, UserRepository users) {
        this.jdbc = jdbc;
        this.users = users;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> overview(String actorEmail) {
        requireAdminId(actorEmail);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("fleetManagers", jdbc.queryForList("""
                SELECT id, full_name AS name, email, phone, is_active AS active
                FROM users WHERE role = 'FLEET_MANAGER' AND is_active = TRUE AND approval_status = 'ACTIVE'
                ORDER BY full_name, id
                """));
        result.put("vehicles", jdbc.queryForList("""
                SELECT v.id, v.title, v.brand, v.model, v.registration_number, v.vendor_id, vendor.full_name AS vendor_name,
                       CASE WHEN EXISTS (SELECT 1 FROM fleet_manager_vehicle_access a WHERE a.vehicle_id = v.id)
                            THEN 'ASSIGNED' ELSE 'PENDING_FLEET_ASSIGNMENT' END AS fleet_assignment_status
                FROM vehicles v JOIN users vendor ON vendor.id = v.vendor_id
                WHERE UPPER(COALESCE(v.approval_status, 'PENDING')) = 'APPROVED'
                ORDER BY v.title, v.id
                """));
        result.put("drivers", jdbc.queryForList("""
                SELECT u.id, u.full_name AS name, u.email, u.phone,
                       'AVAILABLE_DRIVER_POOL' AS fleet_assignment_status
                FROM users u JOIN driver_applications application ON application.user_id = u.id
                WHERE u.role = 'DRIVER' AND u.is_active = TRUE
                  AND UPPER(COALESCE(u.approval_status, 'PENDING')) = 'APPROVED'
                ORDER BY u.full_name, u.id
                """));
        result.put("vehicleGrants", jdbc.queryForList("""
                SELECT a.fleet_manager_id, a.vehicle_id, v.title AS vehicle_name,
                       u.full_name AS fleet_manager_name, a.granted_at
                FROM fleet_manager_vehicle_access a
                JOIN vehicles v ON v.id = a.vehicle_id
                JOIN users u ON u.id = a.fleet_manager_id
                ORDER BY u.full_name, v.title
                """));
        result.put("driverGrants", jdbc.queryForList("""
                SELECT a.fleet_manager_id, a.driver_id, d.full_name AS driver_name,
                       u.full_name AS fleet_manager_name, a.granted_at
                FROM fleet_manager_driver_access a
                JOIN users d ON d.id = a.driver_id
                JOIN users u ON u.id = a.fleet_manager_id
                ORDER BY u.full_name, d.full_name
                """));
        result.put("vendors", jdbc.queryForList("""
                SELECT vendor.id, vendor.full_name AS name, vendor.email, mapping.fleet_manager_id
                FROM users vendor LEFT JOIN fleet_manager_vendor_defaults mapping ON mapping.vendor_id = vendor.id
                WHERE vendor.role = 'VENDOR' AND vendor.is_active = TRUE AND vendor.approval_status = 'APPROVED'
                ORDER BY vendor.full_name, vendor.id
                """));
        return result;
    }

    @Transactional
    public int configureVendor(String actorEmail, long vendorId, long managerId) {
        long adminId = requireAdminId(actorEmail);
        requireFleetManager(managerId);
        if (jdbc.queryForList("""
                SELECT id FROM users WHERE id = ? AND role = 'VENDOR' AND is_active = TRUE
                  AND approval_status = 'APPROVED' FOR UPDATE
                """, Long.class, vendorId).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Approved vendor not found");
        }
        List<Long> current = jdbc.queryForList("""
                SELECT fleet_manager_id FROM fleet_manager_vendor_defaults WHERE vendor_id = ?
                """, Long.class, vendorId);
        if (current.isEmpty()) {
            jdbc.update("""
                    INSERT INTO fleet_manager_vendor_defaults (vendor_id, fleet_manager_id, configured_by)
                    VALUES (?, ?, ?)
                    """, vendorId, managerId, adminId);
        } else if (current.get(0) != managerId) {
            jdbc.update("""
                    UPDATE fleet_manager_vendor_defaults SET fleet_manager_id = ?, configured_by = ? WHERE vendor_id = ?
                    """, managerId, adminId, vendorId);
        }
        int granted = 0;
        for (long vehicleId : jdbc.queryForList("""
                SELECT id FROM vehicles WHERE vendor_id = ? AND approval_status = 'APPROVED'
                ORDER BY id FOR UPDATE
                """, Long.class, vendorId)) {
            granted += assignApprovedVehicle(vehicleId, adminId);
        }
        return granted;
    }

    void lockVehicleVendor(long vehicleId) {
        jdbc.queryForList("""
                SELECT vendor.id FROM vehicles v JOIN users vendor ON vendor.id = v.vendor_id
                WHERE v.id = ? FOR UPDATE OF vendor
                """, Long.class, vehicleId);
    }

    int assignApprovedVehicle(long vehicleId, long adminId) {
        return jdbc.update("""
                INSERT INTO fleet_manager_vehicle_access (fleet_manager_id, vehicle_id, granted_by)
                SELECT mapping.fleet_manager_id, v.id, ?
                FROM vehicles v
                JOIN fleet_manager_vendor_defaults mapping ON mapping.vendor_id = v.vendor_id
                JOIN users manager ON manager.id = mapping.fleet_manager_id
                JOIN users vendor ON vendor.id = mapping.vendor_id
                WHERE v.id = ? AND v.approval_status = 'APPROVED'
                  AND vendor.role = 'VENDOR' AND vendor.is_active = TRUE AND vendor.approval_status = 'APPROVED'
                  AND manager.role = 'FLEET_MANAGER' AND manager.is_active = TRUE AND manager.approval_status = 'ACTIVE'
                  AND NOT EXISTS (SELECT 1 FROM fleet_manager_vehicle_access a WHERE a.vehicle_id = v.id)
                """, adminId, vehicleId);
    }

    public String vehicleAssignmentStatus(long vehicleId) {
        return assignmentStatus("fleet_manager_vehicle_access", "vehicle_id", vehicleId);
    }

    public String driverAssignmentStatus(long driverId) {
        return "AVAILABLE_DRIVER_POOL";
    }

    private String assignmentStatus(String accessTable, String assetColumn, long id) {
        boolean assigned = Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM %s access JOIN users manager ON manager.id = access.fleet_manager_id
                  WHERE access.%s = ? AND manager.role = 'FLEET_MANAGER' AND manager.is_active = TRUE
                    AND manager.approval_status = 'ACTIVE')
                """.formatted(accessTable, assetColumn), Boolean.class, id));
        return assigned ? "ASSIGNED" : "PENDING_FLEET_ASSIGNMENT";
    }

    @Transactional
    public void grantVehicle(String actorEmail, long fleetManagerId, long vehicleId) {
        long adminId = requireAdminId(actorEmail);
        requireFleetManager(fleetManagerId);
        if (jdbc.queryForList("""
                SELECT v.id FROM vehicles v JOIN users vendor ON vendor.id = v.vendor_id
                WHERE v.id = ? AND v.approval_status = 'APPROVED'
                  AND vendor.role = 'VENDOR' AND vendor.is_active = TRUE AND vendor.approval_status = 'APPROVED'
                FOR UPDATE OF v
                """, Long.class, vehicleId).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Approved vehicle not found");
        }
        jdbc.update("""
                INSERT INTO fleet_manager_vehicle_access (fleet_manager_id, vehicle_id, granted_by)
                SELECT ?, ?, ? WHERE NOT EXISTS (
                    SELECT 1 FROM fleet_manager_vehicle_access WHERE fleet_manager_id = ? AND vehicle_id = ?
                )
                """, fleetManagerId, vehicleId, adminId, fleetManagerId, vehicleId);
    }

    @Transactional
    public void revokeVehicle(String actorEmail, long fleetManagerId, long vehicleId) {
        requireAdminId(actorEmail);
        jdbc.update("DELETE FROM fleet_manager_vehicle_access WHERE fleet_manager_id = ? AND vehicle_id = ?",
                fleetManagerId, vehicleId);
    }

    @Transactional
    public void grantDriver(String actorEmail, long fleetManagerId, long driverId) {
        long adminId = requireAdminId(actorEmail);
        requireFleetManager(fleetManagerId);
        if (jdbc.queryForList("""
                SELECT driver.id FROM users driver JOIN driver_applications application ON application.user_id = driver.id
                WHERE driver.id = ? AND driver.role = 'DRIVER' AND driver.is_active = TRUE
                  AND driver.approval_status = 'APPROVED' FOR UPDATE OF driver
                """, Long.class, driverId).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Active approved driver not found");
        }
        jdbc.update("""
                INSERT INTO fleet_manager_driver_access (fleet_manager_id, driver_id, granted_by)
                SELECT ?, ?, ? WHERE NOT EXISTS (
                    SELECT 1 FROM fleet_manager_driver_access WHERE fleet_manager_id = ? AND driver_id = ?
                )
                """, fleetManagerId, driverId, adminId, fleetManagerId, driverId);
    }

    @Transactional
    public void revokeDriver(String actorEmail, long fleetManagerId, long driverId) {
        requireAdminId(actorEmail);
        jdbc.update("DELETE FROM fleet_manager_driver_access WHERE fleet_manager_id = ? AND driver_id = ?",
                fleetManagerId, driverId);
    }

    private long requireAdminId(String email) {
        return users.findByEmail(email.toLowerCase(Locale.ROOT))
                .filter(user -> user.getRole() == RoleName.ADMIN && user.isActive())
                .map(user -> user.getId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN));
    }

    private void requireFleetManager(long id) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM users WHERE id = ? AND role = 'FLEET_MANAGER' AND is_active = TRUE AND approval_status = 'ACTIVE'",
                Integer.class, id);
        if (count == null || count == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Fleet Manager not found");
        }
    }
}
