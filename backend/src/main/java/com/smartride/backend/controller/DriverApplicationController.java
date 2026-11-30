package com.smartride.backend.controller;

import com.smartride.backend.dto.DriverRegistrationRequest;
import com.smartride.backend.service.DriverApplicationService;
import com.smartride.backend.service.FleetManagerOperationsService;
import com.smartride.backend.service.VendorDocumentStorage;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.nio.file.Files;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/driver")
public class DriverApplicationController {
    private final DriverApplicationService service;
    private final FleetManagerOperationsService fleet;
    private final VendorDocumentStorage vendorStorage;

    public DriverApplicationController(DriverApplicationService service, FleetManagerOperationsService fleet,
                                       VendorDocumentStorage vendorStorage) {
        this.service = service;
        this.fleet = fleet;
        this.vendorStorage = vendorStorage;
    }

    @GetMapping("/auth/vehicle-categories")
    public List<String> vehicleCategories() {
        return service.vehicleCategories();
    }

    @GetMapping("/profile")
    public Map<String, Object> profile(Authentication authentication) {
        return service.driverProfile(authentication.getName());
    }

    @GetMapping("/profile/photo")
    public ResponseEntity<FileSystemResource> photo(Authentication authentication) {
        var photo = service.driverPhoto(authentication.getName());
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(photo.contentType()))
                .header("Cache-Control", "no-store")
                .header("X-Content-Type-Options", "nosniff")
                .body(new FileSystemResource(photo.path()));
    }

    @GetMapping("/bookings")
    public Map<String, Object> bookings(Authentication authentication) {
        return fleet.driverBookings(authentication.getName());
    }

    @GetMapping("/bookings/{id}")
    public Map<String, Object> tripDetails(Authentication authentication, @PathVariable long id) {
        return fleet.driverTripDetails(authentication.getName(), id);
    }

    @GetMapping("/bookings/{id}/vendor-photo")
    public ResponseEntity<FileSystemResource> tripVendorPhoto(Authentication authentication, @PathVariable long id) {
        var photo = fleet.driverTripVendorPhoto(authentication.getName(), id);
        var path = vendorStorage.resolve(photo.storageKey());
        if (path == null || !Files.isRegularFile(path)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Vendor photo not found");
        }
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(photo.contentType()))
                .header("Cache-Control", "no-store")
                .header("X-Content-Type-Options", "nosniff")
                .body(new FileSystemResource(path));
    }

    @PutMapping("/assignments/{id}/response")
    public Map<String, Object> respondToAssignment(Authentication authentication, @PathVariable long id,
                                                   @Valid @RequestBody AssignmentResponseRequest request) {
        return fleet.respondToDriverAssignment(authentication.getName(), id, request.decision(), request.reason());
    }

    public record AssignmentResponseRequest(@NotBlank String decision, @Size(max = 500) String reason) {}

    @PutMapping("/bookings/{id}/trip/start")
    public ResponseEntity<Void> startTrip(Authentication authentication, @PathVariable long id) {
        fleet.recordDriverTrip(authentication.getName(), id, false);
        return ResponseEntity.noContent().build();
    }

    @PutMapping("/bookings/{id}/trip/finish")
    public ResponseEntity<Void> finishTrip(Authentication authentication, @PathVariable long id) {
        fleet.recordDriverTrip(authentication.getName(), id, true);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/auth/register")
    public ResponseEntity<Map<String, Object>> register(
            @Valid @RequestPart("application") DriverRegistrationRequest request,
            @RequestPart("drivingLicense") MultipartFile drivingLicense,
            @RequestPart("identityProof") MultipartFile identityProof,
            @RequestPart(value = "profilePhoto", required = false) MultipartFile profilePhoto) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(service.register(request, drivingLicense, identityProof, profilePhoto));
    }
}
