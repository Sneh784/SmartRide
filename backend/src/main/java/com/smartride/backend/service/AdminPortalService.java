package com.smartride.backend.service;

import com.smartride.backend.dto.AdminChangePasswordRequest;
import com.smartride.backend.dto.AdminProfileUpdateRequest;
import com.smartride.backend.dto.AdminStatusRequest;
import com.smartride.backend.entity.User;
import com.smartride.backend.repository.AdminPortalRepository;
import com.smartride.backend.repository.UserRepository;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

@Service
public class AdminPortalService {
    private static final Set<String> MANAGED_ROLES = Set.of("VENDOR", "DRIVER", "CUSTOMER", "FLEET_MANAGER");
    private static final Set<String> APPROVAL_STATUSES = Set.of("PENDING", "APPROVED", "REJECTED", "SUSPENDED", "ACTIVE");
    private final AdminPortalRepository repository;
    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final ApprovalEmailNotificationService approvalEmails;
    private final AdminFleetManagerScopeService fleetAccess;

    public AdminPortalService(AdminPortalRepository repository, UserRepository userRepository,
                              PasswordEncoder passwordEncoder, ApprovalEmailNotificationService approvalEmails,
                              AdminFleetManagerScopeService fleetAccess) {
        this.repository = repository;
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.approvalEmails = approvalEmails;
        this.fleetAccess = fleetAccess;
    }

    public Map<String, Object> dashboard(String period) {
        String bucket = switch (period.toLowerCase(Locale.ROOT)) {
            case "day", "daily" -> "day";
            case "week", "weekly" -> "week";
            case "year", "yearly" -> "year";
            default -> "month";
        };
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("statistics", repository.dashboard());
        result.put("revenue", repository.revenue(bucket));
        result.put("activities", repository.recentActivity());
        result.put("unreadNotifications", repository.unreadNotifications());
        return result;
    }

    public List<Map<String, Object>> users(String role, String status, String search) {
        String normalizedRole = role.toUpperCase(Locale.ROOT);
        if (!MANAGED_ROLES.contains(normalizedRole)) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        if ("VENDOR".equals(normalizedRole)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Use the vendor application review workflow");
        }
        return repository.users(normalizedRole, empty(status), empty(search));
    }

    @Transactional
    public void setUserStatus(String actor, long userId, String role, AdminStatusRequest request) {
        String normalizedRole = role.toUpperCase(Locale.ROOT);
        if (!MANAGED_ROLES.contains(normalizedRole)) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        if ("VENDOR".equals(normalizedRole)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Use the vendor application review workflow");
        }
        String actualRole;
        try { actualRole = repository.userRole(userId); }
        catch (Exception notFound) { throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Account not found"); }
        if (!normalizedRole.equals(actualRole)) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Account not found");

        String status = request.status().trim().toUpperCase(Locale.ROOT);
        Set<String> allowed = "CUSTOMER".equals(normalizedRole)
                ? Set.of("ACTIVE", "SUSPENDED") : Set.of("PENDING", "APPROVED", "REJECTED", "SUSPENDED");
        if (!allowed.contains(status)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid account status");
        String reason = request.reason() == null ? null : request.reason().trim();
        if ("REJECTED".equals(status) && (reason == null || reason.isBlank())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A rejection reason is required");
        }
        if ("DRIVER".equals(normalizedRole) && "APPROVED".equals(status)) {
            User admin = requireAdmin(actor);
            if (repository.approveDriver(userId, admin.getId()) == 0) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "Only pending driver accounts can be approved");
            }
            // The approval update holds the driver row lock until this transaction commits.
            if ("NOT_SENT".equals(approvalEmails.status(userId, "DRIVER").get("emailStatus"))) {
                User driver = userRepository.findById(userId)
                        .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Account not found"));
                approvalEmails.queue(driver, "DRIVER");
            }
        } else if (repository.setUserStatus(userId, normalizedRole, status, reason) == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Account not found");
        }
        repository.audit(actor, status, normalizedRole, userId, reason);
    }

    public Map<String, Object> approvalEmailStatus(long userId, String role) {
        return approvalEmails.status(userId, role);
    }

    @Transactional
    public void reactivateDriver(String actor, long userId) {
        requireAdmin(actor);
        if (repository.reactivateDriver(userId) == 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Only suspended drivers can be reactivated");
        }
        repository.audit(actor, "REACTIVATED", "DRIVER", userId, null);
    }

    @Transactional
    public void deleteDriver(String actor, long userId) {
        requireAdmin(actor);
        if (repository.deleteDriver(userId) == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Driver account not found");
        }
        repository.audit(actor, "DELETED", "DRIVER", userId, null);
    }

    @Transactional
    public Map<String, Object> retryApprovalEmail(String actor, long userId, String role) {
        requireAdmin(actor);
        String normalizedRole = role.toUpperCase(Locale.ROOT);
        if (!"DRIVER".equals(normalizedRole)) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        User driver = userRepository.findById(userId)
                .filter(user -> user.getRole() != null && user.getRole().name().equals(normalizedRole))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Driver account not found"));
        if (!driver.isActive() || !"APPROVED".equalsIgnoreCase(driver.getApprovalStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Only active, approved drivers can receive an approval email");
        }
        return approvalEmails.retry(userId, normalizedRole);
    }

    public List<Map<String, Object>> vehicles(String status, String search) {
        return repository.vehicles(empty(status), empty(search));
    }

    @Transactional(readOnly = true, isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public Map<String, Object> vendorVehicles(long applicationId, String status, String category, String search,
                                               int page, int size) {
        if (page < 0 || size < 1 || size > 100) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid vehicle page or size");
        }
        String approval = empty(status).toUpperCase(Locale.ROOT);
        if (!approval.isEmpty() && !Set.of("APPROVED", "PENDING", "REJECTED", "SUSPENDED").contains(approval)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid vehicle approval status");
        }
        Map<String, Object> vendor = repository.vendorForApplication(applicationId);
        if (vendor == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Vendor application not found");

        long vendorId = ((Number) vendor.get("id")).longValue();
        String selectedCategory = empty(category);
        String query = empty(search);
        long total = repository.vendorVehicleCount(vendorId, approval, selectedCategory, query);
        return Map.of(
                "vendor", vendor,
                "statistics", repository.vendorVehicleStatistics(vendorId),
                "categories", repository.vendorVehicleCategories(vendorId),
                "items", repository.vendorVehicles(vendorId, approval, selectedCategory, query, size, (long) page * size),
                "totalElements", total,
                "totalPages", (total + size - 1) / size);
    }

    @Transactional
    public void setVehicleStatus(String actor, long vehicleId, AdminStatusRequest request) {
        User admin = requireAdmin(actor);
        fleetAccess.lockVehicleVendor(vehicleId);
        String status = request.status().trim().toUpperCase(Locale.ROOT);
        if (!Set.of("APPROVED", "REJECTED", "SUSPENDED").contains(status)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid vehicle status");
        }
        String reason = request.reason() == null ? null : request.reason().trim();
        if ("REJECTED".equals(status) && (reason == null || reason.isBlank())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A rejection reason is required");
        }
        if (repository.setVehicleStatus(vehicleId, status, reason) == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Vehicle not found");
        }
        if ("APPROVED".equals(status)) fleetAccess.assignApprovedVehicle(vehicleId, admin.getId());
        repository.audit(actor, status, "VEHICLE", vehicleId, reason);
    }

    public String driverFleetAssignmentStatus(long id) { return "AVAILABLE_DRIVER_POOL"; }

    public String vehicleFleetAssignmentStatus(long id) { return fleetAccess.vehicleAssignmentStatus(id); }

    public List<Map<String, Object>> bookings(String status, String search) {
        return repository.bookings(empty(status), empty(search));
    }

    public List<Map<String, Object>> payments(String status, String search) {
        return repository.payments(empty(status), empty(search));
    }

    public List<Map<String, Object>> kyc() { return repository.kyc(); }

    public List<Map<String, Object>> support(String status) { return repository.support(empty(status)); }

    @Transactional
    public void setSupportStatus(String actor, long ticketId, AdminStatusRequest request) {
        String status = request.status().trim().toUpperCase(Locale.ROOT);
        if (!Set.of("OPEN", "IN_PROGRESS", "RESOLVED", "CLOSED").contains(status)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid ticket status");
        }
        if (repository.setSupportStatus(ticketId, status, actor) == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Support ticket not found");
        }
    }

    public List<Map<String, Object>> notifications() { return repository.notifications(); }
    public long unreadNotifications() { return repository.unreadNotifications(); }
    public void markNotificationRead(long id) {
        if (repository.markNotificationRead(id) == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
    }

    public Map<String, Object> profile(String email) { return repository.adminProfile(email); }

    @Transactional
    public void updateProfile(String email, AdminProfileUpdateRequest request) {
        User user = requireAdmin(email);
        repository.updateAdminName(user.getId(), request.name().trim());
    }

    public List<Map<String, Object>> settings() { return repository.settings(); }

    @Transactional
    public void saveSetting(String email, String key, String value) {
        if (!Set.of("rentalPolicy", "cancellationPolicy", "securityDeposit", "notificationPreferences").contains(key)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown platform setting");
        }
        if (value == null || value.isBlank() || value.length() > 2000) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Setting value is required");
        }
        User admin = requireAdmin(email);
        repository.saveSetting(email, admin.getId(), key, value.trim());
    }

    @Transactional
    public void changePassword(String email, AdminChangePasswordRequest request) {
        User admin = requireAdmin(email);
        if (!passwordEncoder.matches(request.currentPassword(), admin.getPassword())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Current password is incorrect");
        }
        if (request.currentPassword().equals(request.newPassword())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "New password must differ from the current password");
        }
        repository.changePassword(admin.getId(), passwordEncoder.encode(request.newPassword()));
    }

    private User requireAdmin(String email) {
        User user = userRepository.findByEmail(email.toLowerCase(Locale.ROOT))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED));
        boolean admin = user.getRole() != null && user.getRole().name().equals("ADMIN");
        if (!admin || !user.isActive()) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        return user;
    }

    private static String empty(String value) { return value == null ? "" : value.trim(); }
}
