package com.smartride.backend.controller;

import com.smartride.backend.dto.VendorVehicleRequest;
import com.smartride.backend.service.VendorDocumentStorage;
import com.smartride.backend.service.VendorOperationsService;
import jakarta.validation.Valid;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/admin/vehicles")
public class AdminVehicleController {
    private final VendorOperationsService vehicles;
    private final VendorDocumentStorage storage;

    public AdminVehicleController(VendorOperationsService vehicles, VendorDocumentStorage storage) {
        this.vehicles = vehicles;
        this.storage = storage;
    }

    @GetMapping("/eligible-vendors")
    public List<Map<String, Object>> eligibleVendors() {
        return vehicles.eligibleVehicleVendors();
    }

    @PostMapping
    public ResponseEntity<Map<String, Object>> create(@RequestParam long vendorId,
                                                       @Valid @RequestBody VendorVehicleRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(vehicles.createAdminVehicle(vendorId, request));
    }

    @GetMapping("/{id}")
    public Map<String, Object> get(@PathVariable long id) {
        return vehicles.adminVehicle(id);
    }

    @PutMapping("/{id}")
    public Map<String, Object> update(@PathVariable long id, @Valid @RequestBody VendorVehicleRequest request) {
        return vehicles.updateAdminVehicle(id, request);
    }

    @GetMapping("/{id}/media")
    public List<Map<String, Object>> media(@PathVariable long id) {
        return vehicles.adminVehicleMedia(id);
    }

    @PostMapping(path = "/{id}/media", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<Void> upload(
            @PathVariable long id,
            @RequestPart(required = false) List<MultipartFile> photos,
            @RequestPart(required = false) List<MultipartFile> registrationDocuments,
            @RequestPart(required = false) List<MultipartFile> insuranceDocuments,
            @RequestPart(required = false) List<MultipartFile> pucDocuments) {
        vehicles.uploadAdminVehicleMedia(id, photos, registrationDocuments, insuranceDocuments, pucDocuments);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/{id}/media/{mediaId}")
    public ResponseEntity<?> file(@PathVariable long id, @PathVariable long mediaId) {
        return serveFile(vehicles.adminVehicleMediaFile(id, mediaId), storage);
    }

    static ResponseEntity<?> serveFile(VendorOperationsService.VehicleMediaFile media, VendorDocumentStorage storage) {
        if (media.secureUrl() != null && media.secureUrl().startsWith("https://")) {
            return ResponseEntity.status(HttpStatus.FOUND)
                    .header(HttpHeaders.CACHE_CONTROL, "no-store")
                    .location(URI.create(media.secureUrl()))
                    .build();
        }
        Path path = storage.resolve(media.storageKey());
        if (!Files.isRegularFile(path)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Vehicle file not found");
        }
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(media.contentType()))
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.inline().filename(media.originalName(), StandardCharsets.UTF_8).build().toString())
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .header("X-Content-Type-Options", "nosniff")
                .body(new FileSystemResource(path));
    }

    @DeleteMapping("/{id}/media/{mediaId}")
    public ResponseEntity<Void> deleteFile(@PathVariable long id, @PathVariable long mediaId) {
        vehicles.deleteAdminVehicleMedia(id, mediaId);
        return ResponseEntity.noContent().build();
    }
}
