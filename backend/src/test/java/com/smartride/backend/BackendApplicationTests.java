package com.smartride.backend;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartride.backend.entity.Role;
import com.smartride.backend.entity.User;
import com.smartride.backend.enums.RoleName;
import com.smartride.backend.repository.RoleRepository;
import com.smartride.backend.repository.UserRepository;
import com.smartride.backend.repository.VendorApplicationRepository;
import com.smartride.backend.security.JwtService;
import com.smartride.backend.driver.service.DriverDocumentStorage;
import com.smartride.backend.service.CustomerKycDocumentStorage;
import com.smartride.backend.service.CloudinaryImageStorage;
import com.smartride.backend.service.VendorDocumentStorage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.boot.test.mock.mockito.MockBean;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "smartride.admin.initialization-enabled=false")
@AutoConfigureMockMvc
class BackendApplicationTests {
	@Autowired
	private VendorApplicationRepository vendorApplicationRepository;

	@Autowired
	private UserRepository userRepository;

	@Autowired
	private RoleRepository roleRepository;

	@Autowired
	private JwtService jwtService;

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private ObjectMapper objectMapper;

	@Autowired
	private JdbcTemplate jdbcTemplate;

	@MockBean
	private VendorDocumentStorage vendorDocumentStorage;

	@MockBean
	private DriverDocumentStorage driverDocumentStorage;

	@MockBean
	private CustomerKycDocumentStorage customerKycDocumentStorage;

	@MockBean
	private CloudinaryImageStorage cloudinaryImageStorage;

	@TempDir
	private Path tempDir;

	@Test
	void contextLoads() {
	}

	@Test
	void vendorApplicationsCanBeSearchedWithoutOptionalFilters() {
		var result = vendorApplicationRepository.search("", "", null, null,
				PageRequest.of(0, 10, Sort.by(Sort.Direction.DESC, "submittedAt")));

		org.junit.jupiter.api.Assertions.assertNotNull(result);
	}

	@Test
	void validPublicVendorRegistrationCreatesPendingApplication() throws Exception {
		String suffix = UUID.randomUUID().toString();
		String email = "vendor-" + suffix + "@example.com";
		byte[] pdf = "%PDF-1.4\nvendor test document".getBytes(StandardCharsets.UTF_8);
		byte[] png = new byte[] {(byte) 0x89, 'P', 'N', 'G', 0x0d, 0x0a, 0x1a, 0x0a};
		when(cloudinaryImageStorage.store(any(), anyString(), anyBoolean())).thenAnswer(invocation -> {
			boolean imageOnly = invocation.getArgument(2);
			String folder = invocation.getArgument(1);
			String contentType = imageOnly ? "image/png" : "application/pdf";
			String id = folder + "/" + UUID.randomUUID() + (imageOnly ? "" : ".pdf");
			return new CloudinaryImageStorage.StoredAsset(id, "https://res.cloudinary.com/test/" + id,
					imageOnly ? "profile.png" : "document.pdf", contentType, imageOnly ? "image" : "raw");
		});

		var application = Map.ofEntries(
				Map.entry("fullName", "Integration Vendor"),
				Map.entry("email", email),
				Map.entry("mobileNumber", "9876543210"),
				Map.entry("password", "StrongPass1!"),
				Map.entry("confirmPassword", "StrongPass1!"),
				Map.entry("businessAddress", "1 Test Street"),
				Map.entry("city", "Bengaluru"),
				Map.entry("state", "Karnataka"),
				Map.entry("pincode", "560001"),
				Map.entry("termsAccepted", true),
				Map.entry("vendorPoliciesAccepted", true));
		MockMultipartFile applicationPart = new MockMultipartFile(
				"application", "", MediaType.APPLICATION_JSON_VALUE, objectMapper.writeValueAsBytes(application));

		mockMvc.perform(multipart("/api/vendor/auth/register")
						.file(applicationPart)
						.file(new MockMultipartFile("profileImage", "profile.png", "image/png", png))
						.file(new MockMultipartFile("identityProof", "identity.pdf", "application/pdf", pdf))
						.file(new MockMultipartFile("panCard", "pan.pdf", "application/pdf", pdf)))
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.status").value("PENDING"))
				.andExpect(jsonPath("$.email").value(email));

		String applicationNumber = jdbcTemplate.queryForObject(
				"SELECT application_number FROM vendor_applications WHERE user_id = "
						+ "(SELECT id FROM users WHERE email = ?)", String.class, email);
		org.junit.jupiter.api.Assertions.assertEquals(1, jdbcTemplate.queryForObject("""
				SELECT COUNT(*) FROM vendor_applications
				WHERE application_number = ? AND business_name IS NULL
				  AND business_type IS NULL AND business_address = '1 Test Street'
				  AND business_email IS NULL AND business_mobile IS NULL AND registration_number IS NULL
				""", Integer.class, applicationNumber));
		User admin = createDashboardUser(RoleName.ADMIN, "Vendor Verification Admin",
				"vendor-review-" + suffix + "@example.com", "APPROVED", true);
		String auth = "Bearer " + jwtService.generateToken(admin.getEmail());
		long applicationId = jdbcTemplate.queryForObject(
				"SELECT id FROM vendor_applications WHERE application_number = ?", Long.class, applicationNumber);
		String adminPath = "/api/admin/vendors/" + applicationId;
		mockMvc.perform(get(adminPath).header("Authorization", auth))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.businessAddress").value("1 Test Street"))
				.andExpect(jsonPath("$.businessEmail").doesNotHaveJsonPath())
				.andExpect(jsonPath("$.businessMobile").doesNotHaveJsonPath())
				.andExpect(jsonPath("$.registrationNumber").doesNotHaveJsonPath())
				.andExpect(jsonPath("$.documents.length()").value(3));
		mockMvc.perform(get(adminPath + "/vehicles").header("Authorization", auth))
				.andExpect(status().isOk()).andExpect(jsonPath("$.statistics.total").value(0));
		org.junit.jupiter.api.Assertions.assertEquals(3, jdbcTemplate.queryForObject("""
				SELECT COUNT(*) FROM vendor_documents d
				JOIN vendor_applications a ON a.id = d.application_id
				WHERE a.application_number = ?
				""", Integer.class, applicationNumber));
		org.junit.jupiter.api.Assertions.assertEquals(1, jdbcTemplate.queryForObject("""
				SELECT COUNT(*) FROM vendor_documents d
				JOIN vendor_applications a ON a.id = d.application_id
				WHERE a.application_number = ? AND d.document_type = 'PROFILE_IMAGE'
				  AND d.content_type = 'image/png'
				""", Integer.class, applicationNumber));
		org.junit.jupiter.api.Assertions.assertEquals(1, jdbcTemplate.queryForObject("""
				SELECT COUNT(*) FROM vendor_documents d
				JOIN vendor_applications a ON a.id = d.application_id
				WHERE a.application_number = ? AND d.document_type = 'PAN_CARD'
				  AND d.content_type = 'application/pdf'
				""", Integer.class, applicationNumber));
		verify(cloudinaryImageStorage, times(3)).store(any(), anyString(), anyBoolean());

		mockMvc.perform(multipart("/api/vendor/auth/register")
						.file(applicationPart)
						.file(new MockMultipartFile("profileImage", "profile.png", "image/png", png))
						.file(new MockMultipartFile("identityProof", "identity.pdf", "application/pdf", pdf))
						.file(new MockMultipartFile("panCard", "pan.pdf", "application/pdf", pdf)))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.message").value("An account with this email already exists"));

		jdbcTemplate.update("""
				UPDATE vendor_applications SET business_name = 'Integration Rentals', business_type = 'Individual',
				    business_email = ?, business_mobile = ?, registration_number = ?
				WHERE id = ?
				""", "legacy@example.com", "9876543211", "LEGACY-REG", applicationId);
		mockMvc.perform(get(adminPath).header("Authorization", auth))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.businessName").value("Integration Rentals"))
				.andExpect(jsonPath("$.businessEmail").value("legacy@example.com"))
				.andExpect(jsonPath("$.businessMobile").value("9876543211"))
				.andExpect(jsonPath("$.registrationNumber").value("LEGACY-REG"));
	}

	@Test
	void adminCanFetchSearchAndFilterRegisteredCustomers() throws Exception {
		String suffix = UUID.randomUUID().toString();
		User admin = createDashboardUser(RoleName.ADMIN, "Customer Review Admin",
				"admin-" + suffix + "@example.com", "APPROVED", true);
		User customer = createDashboardUser(RoleName.CUSTOMER, "Customer " + suffix,
				"customer-" + suffix + "@example.com", null, true);
		String auth = "Bearer " + jwtService.generateToken(admin.getEmail());
		String path = "/api/admin/users/customer";

		mockMvc.perform(get(path).param("search", suffix).param("status", "ACTIVE").header("Authorization", auth))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.length()").value(1))
				.andExpect(jsonPath("$[0].email").value(customer.getEmail()))
				.andExpect(jsonPath("$[0].status").value("ACTIVE"));
		mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch(path + "/" + customer.getId() + "/status")
						.header("Authorization", auth).contentType(MediaType.APPLICATION_JSON)
						.content("{\"status\":\"SUSPENDED\"}"))
				.andExpect(status().isOk());
		mockMvc.perform(get(path).param("search", suffix).param("status", "SUSPENDED").header("Authorization", auth))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.length()").value(1))
				.andExpect(jsonPath("$[0].status").value("SUSPENDED"));
	}

	@Test
	void adminCanDeleteVendorWhileRetainingTheApplicationRecord() throws Exception {
		String suffix = UUID.randomUUID().toString();
		User admin = createDashboardUser(RoleName.ADMIN, "Vendor Review Admin",
				"admin-" + suffix + "@example.com", "APPROVED", true);
		User vendor = createDashboardUser(RoleName.VENDOR, "Vendor To Delete",
				"vendor-" + suffix + "@example.com", "APPROVED", true);
		jdbcTemplate.update("""
				INSERT INTO vendor_applications (user_id, application_number, business_name,
				    business_type, business_email, business_mobile, business_address, city, state,
				    pincode, status, submitted_at)
				VALUES (?, ?, 'Test Rentals', 'Individual', ?, '9876543210', '1 Test Street',
				    'Pune', 'Maharashtra', '411001', 'APPROVED', CURRENT_TIMESTAMP)
				""", vendor.getId(), "SRV-" + suffix.substring(0, 12), vendor.getEmail());
		long applicationId = jdbcTemplate.queryForObject(
				"SELECT id FROM vendor_applications WHERE user_id = ?", Long.class, vendor.getId());
		String path = "/api/admin/vendors/" + applicationId;
		String adminToken = "Bearer " + jwtService.generateToken(admin.getEmail());

		mockMvc.perform(delete(path).header("Authorization", "Bearer " + jwtService.generateToken(vendor.getEmail())))
				.andExpect(status().isForbidden());
		mockMvc.perform(delete(path).header("Authorization", adminToken)).andExpect(status().isNoContent());
		mockMvc.perform(delete(path).header("Authorization", adminToken)).andExpect(status().isNoContent());
		mockMvc.perform(get(path).header("Authorization", adminToken)).andExpect(status().isNotFound());
		mockMvc.perform(get("/api/admin/vendors").param("search", vendor.getEmail()).header("Authorization", adminToken))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.totalElements").value(0));

		org.junit.jupiter.api.Assertions.assertFalse(userRepository.findById(vendor.getId()).orElseThrow().isActive());
		org.junit.jupiter.api.Assertions.assertEquals("DELETED", jdbcTemplate.queryForObject(
				"SELECT status FROM vendor_applications WHERE id = ?", String.class, applicationId));
		org.junit.jupiter.api.Assertions.assertEquals(1, jdbcTemplate.queryForObject("""
				SELECT COUNT(*) FROM admin_audit_log
				WHERE entity_id = ? AND entity_type = 'VENDOR_APPLICATION' AND action = 'DELETED'
				""", Integer.class, applicationId));
	}

	@Test
	void driverApplicationIsPendingUntilAdminApprovesIt() throws Exception {
		String suffix = UUID.randomUUID().toString();
		String email = "driver-" + suffix + "@example.com";
		String licenseNumber = "DL" + suffix.substring(0, 10).replace("-", "").toUpperCase();
		byte[] pdf = "%PDF-1.4\ndriver test document".getBytes(StandardCharsets.UTF_8);
		byte[] png = new byte[] {(byte) 0x89, 'P', 'N', 'G', 0x0d, 0x0a, 0x1a, 0x0a};
		when(driverDocumentStorage.store(any())).thenAnswer(invocation -> {
			MockMultipartFile file = invocation.getArgument(0);
			return new DriverDocumentStorage.StoredFile(UUID.randomUUID() + ".pdf",
					file.getOriginalFilename(), "application/pdf");
		});
		when(driverDocumentStorage.storeImage(any())).thenAnswer(invocation -> {
			MockMultipartFile file = invocation.getArgument(0);
			return new DriverDocumentStorage.StoredFile(UUID.randomUUID() + ".png",
					file.getOriginalFilename(), "image/png");
		});
		Path storedPhoto = Files.write(tempDir.resolve("profile.png"), png);
		when(driverDocumentStorage.resolve(anyString())).thenReturn(storedPhoto);

		var application = Map.ofEntries(
				Map.entry("fullName", "Integration Driver"),
				Map.entry("email", email),
				Map.entry("mobileNumber", "9876543210"),
				Map.entry("password", "StrongPass1!"),
				Map.entry("confirmPassword", "StrongPass1!"),
				Map.entry("dateOfBirth", "1990-01-01"),
				Map.entry("address", "1 Driver Test Street"),
				Map.entry("city", "Bengaluru"),
				Map.entry("state", "Karnataka"),
				Map.entry("pincode", "560001"),
				Map.entry("licenseNumber", licenseNumber),
				Map.entry("licenseExpiryDate", java.time.LocalDate.now().plusYears(5).toString()),
				Map.entry("drivingExperienceYears", 10),
				Map.entry("vehicleCategories", java.util.List.of("Cars", "Passenger Vehicles")),
				Map.entry("termsAccepted", true),
				Map.entry("driverPoliciesAccepted", true));
		MockMultipartFile applicationPart = new MockMultipartFile(
				"application", "", MediaType.APPLICATION_JSON_VALUE, objectMapper.writeValueAsBytes(application));

		mockMvc.perform(multipart("/api/driver/auth/register")
						.file(applicationPart)
						.file(new MockMultipartFile("drivingLicense", "license.pdf", "application/pdf", pdf))
						.file(new MockMultipartFile("identityProof", "identity.pdf", "application/pdf", pdf))
						.file(new MockMultipartFile("profilePhoto", "profile.png", "image/png", png)))
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.status").value("PENDING"))
				.andExpect(jsonPath("$.email").value(email));

		User driver = userRepository.findByEmail(email).orElseThrow();
		org.junit.jupiter.api.Assertions.assertEquals(RoleName.DRIVER, driver.getRole());
		org.junit.jupiter.api.Assertions.assertFalse(driver.isActive());
		org.junit.jupiter.api.Assertions.assertEquals("PENDING", driver.getApprovalStatus());

		mockMvc.perform(post("/api/v1/auth/login")
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsBytes(Map.of("email", email, "password", "StrongPass1!"))))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.message").value("Your driver application is pending administrator approval"));

		String adminEmail = "driver-review-" + suffix + "@example.com";
		Role adminRole = roleRepository.findByName(RoleName.ADMIN).orElseThrow();
		User admin = new User();
		admin.setFirstName("Review");
		admin.setLastName("Admin");
		admin.setFullName("Review Admin");
		admin.setEmail(adminEmail);
		admin.setPassword("not-used-by-this-request");
		admin.setRole(RoleName.ADMIN);
		admin.setRoles(Set.of(adminRole));
		admin.setActive(true);
		userRepository.saveAndFlush(admin);
		String token = jwtService.generateToken(adminEmail);

		mockMvc.perform(get("/api/admin/drivers")
						.param("status", "PENDING")
						.header("Authorization", "Bearer " + token))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$[0].license_number").value(licenseNumber))
				.andExpect(jsonPath("$[0].vehicle_categories").value("Cars, Passenger Vehicles"))
				.andExpect(jsonPath("$[0].profile_photo_original_name").value("profile.png"));

		mockMvc.perform(get("/api/admin/drivers/" + driver.getId() + "/documents/PHOTO")
						.header("Authorization", "Bearer " + token))
				.andExpect(status().isOk())
				.andExpect(content().contentType(MediaType.IMAGE_PNG))
				.andExpect(content().bytes(png));

		String statusPath = "/api/admin/users/DRIVER/" + driver.getId() + "/status";
		mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch(statusPath)
						.header("Authorization", "Bearer " + token)
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"status\":\"APPROVED\"}"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.emailAttemptCount").value(1))
				.andExpect(jsonPath("$.status").value("APPROVED"));

		mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch(statusPath)
						.header("Authorization", "Bearer " + token)
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"status\":\"PENDING\"}"))
				.andExpect(status().isOk());
		mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch(statusPath)
						.header("Authorization", "Bearer " + token)
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"status\":\"APPROVED\"}"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.emailAttemptCount").value(1))
				.andExpect(jsonPath("$.status").value("APPROVED"));

		org.junit.jupiter.api.Assertions.assertTrue(userRepository.findByEmail(email).orElseThrow().isActive());
		mockMvc.perform(post("/api/v1/auth/login")
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsBytes(Map.of("email", email, "password", "StrongPass1!"))))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.role").value("DRIVER"));

		String driverPath = "/api/admin/drivers/" + driver.getId();
		String reactivatePath = driverPath + "/reactivate";
		String adminAuth = "Bearer " + token;
		String driverAuth = "Bearer " + jwtService.generateToken(email);
		mockMvc.perform(delete(driverPath).header("Authorization", driverAuth)).andExpect(status().isForbidden());
		mockMvc.perform(put(reactivatePath).header("Authorization", adminAuth)).andExpect(status().isConflict());
		mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch(statusPath)
						.header("Authorization", adminAuth).contentType(MediaType.APPLICATION_JSON)
						.content("{\"status\":\"SUSPENDED\"}"))
				.andExpect(status().isOk());
		mockMvc.perform(put(reactivatePath).header("Authorization", adminAuth)).andExpect(status().isNoContent());
		mockMvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsBytes(Map.of("email", email, "password", "StrongPass1!"))))
				.andExpect(status().isOk()).andExpect(jsonPath("$.role").value("DRIVER"));
		org.junit.jupiter.api.Assertions.assertEquals(1, jdbcTemplate.queryForObject("""
				SELECT attempt_count FROM approval_email_notifications WHERE user_id = ? AND account_type = 'DRIVER'
				""", Integer.class, driver.getId()));

		mockMvc.perform(delete(driverPath).header("Authorization", adminAuth)).andExpect(status().isNoContent());
		mockMvc.perform(get("/api/admin/drivers").param("search", email).header("Authorization", adminAuth))
				.andExpect(status().isOk()).andExpect(jsonPath("$").isEmpty());
		mockMvc.perform(put(reactivatePath).header("Authorization", adminAuth)).andExpect(status().isConflict());
		mockMvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsBytes(Map.of("email", email, "password", "StrongPass1!"))))
				.andExpect(status().isBadRequest());
		org.junit.jupiter.api.Assertions.assertEquals("DELETED", userRepository.findById(driver.getId()).orElseThrow().getApprovalStatus());
		org.junit.jupiter.api.Assertions.assertEquals(1, jdbcTemplate.queryForObject(
				"SELECT COUNT(*) FROM driver_applications WHERE user_id = ?", Integer.class, driver.getId()));
	}

	@Test
	void customerCanRequestAvailableVehicleAndOverlappingRequestsAreRejected() throws Exception {
		String suffix = UUID.randomUUID().toString();
		String email = "customer-booking-" + suffix + "@example.com";
		User vendor = createDashboardUser(RoleName.VENDOR, "Booking Vendor " + suffix,
				"booking-vendor-" + suffix + "@example.com", "APPROVED", true);
		User fleetManager = createDashboardUser(RoleName.FLEET_MANAGER, "Booking Manager " + suffix,
				"booking-manager-" + suffix + "@example.com", "ACTIVE", true);
		Role customerRole = roleRepository.findByName(RoleName.CUSTOMER).orElseThrow();
		User customer = new User();
		customer.setFirstName("Booking");
		customer.setLastName("Customer");
		customer.setFullName("Booking Customer");
		customer.setEmail(email);
		customer.setPhone("9876500000");
		customer.setPassword("not-used-by-this-request");
		customer.setRole(RoleName.CUSTOMER);
		customer.setRoles(Set.of(customerRole));
		customer.setActive(true);
		userRepository.saveAndFlush(customer);

		String vehicleTitle = "Customer booking test " + suffix;
		jdbcTemplate.update("""
				INSERT INTO vehicles (vendor_id, title, brand, model, registration_number,
				                      category, city, location, daily_rate, with_driver_rate,
				                      availability_status, approval_status)
				VALUES (?, ?, 'Test Brand', 'Test Model', ?, 'Cars', 'Bengaluru', 'Test pickup',
				        2500, 3200, 'AVAILABLE', 'APPROVED')
				""", vendor.getId(), vehicleTitle, "CB-" + suffix);
		Long vehicleId = jdbcTemplate.queryForObject(
				"SELECT id FROM vehicles WHERE title = ?", Long.class, vehicleTitle);
		jdbcTemplate.update("INSERT INTO fleet_manager_vehicle_access (fleet_manager_id, vehicle_id) VALUES (?, ?)",
				fleetManager.getId(), vehicleId);
		String token = jwtService.generateToken(email);
		String fleetManagerToken = jwtService.generateToken(fleetManager.getEmail());
		String vendorToken = jwtService.generateToken(vendor.getEmail());
		java.time.LocalDateTime pickup = java.time.LocalDateTime.now().plusDays(2).withSecond(0).withNano(0);
		java.time.LocalDateTime returnDate = pickup.plusDays(3);
		Map<String, Object> request = Map.of(
				"vehicleId", vehicleId,
				"bookingType", "WITHOUT_DRIVER",
				"pickupDate", pickup.toString(),
				"returnDate", returnDate.toString(),
				"pickupLocation", "Test pickup",
				"returnLocation", "Test return");

		mockMvc.perform(post("/api/v1/bookings")
						.header("Authorization", "Bearer " + token)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsBytes(request)))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.message").value("Upload both Government ID and Driving Licence documents before booking without a driver"));
		jdbcTemplate.update("""
				INSERT INTO customer_kyc_documents
					(customer_id, document_category, document_type, status, document_storage_key)
				VALUES (?, 'GOVERNMENT_ID', 'NATIONAL_ID', 'UPLOADED', 'test-government-id')
				""", customer.getId());
		mockMvc.perform(post("/api/v1/bookings")
						.header("Authorization", "Bearer " + token)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsBytes(request)))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.message").value("Upload both Government ID and Driving Licence documents before booking without a driver"));
		jdbcTemplate.update("""
				INSERT INTO customer_kyc_documents
					(customer_id, document_category, document_type, status, document_storage_key)
				VALUES (?, 'DRIVING_LICENSE', 'DRIVING_LICENSE', 'UPLOADED', 'test-driving-license')
				""", customer.getId());

		mockMvc.perform(post("/api/v1/bookings")
						.header("Authorization", "Bearer " + token)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsBytes(request)))
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.status").value("PENDING"))
				.andExpect(jsonPath("$.paymentStatus").value("PENDING"))
				.andExpect(jsonPath("$.amount").value(7500));

		mockMvc.perform(post("/api/v1/bookings")
						.header("Authorization", "Bearer " + token)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsBytes(request)))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.message").value("This vehicle is already requested or reserved for those dates"));

		Long bookingId = jdbcTemplate.queryForObject(
				"SELECT id FROM bookings WHERE customer_id = ? AND vehicle_id = ?",
				Long.class, customer.getId(), vehicleId);
		org.junit.jupiter.api.Assertions.assertEquals(customer.getId(), jdbcTemplate.queryForObject(
				"SELECT customer_id FROM bookings WHERE id = ?", Long.class, bookingId));
		org.junit.jupiter.api.Assertions.assertEquals(vehicleId, jdbcTemplate.queryForObject(
				"SELECT vehicle_id FROM bookings WHERE id = ?", Long.class, bookingId));
		mockMvc.perform(get("/api/vendor/bookings")
						.param("status", "PENDING")
						.header("Authorization", "Bearer " + vendorToken))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$[0].id").value(bookingId))
				.andExpect(jsonPath("$[0].vehicle_id").value(vehicleId))
				.andExpect(jsonPath("$[0].customer_name").value("Booking Customer"));
		mockMvc.perform(get("/api/fleet-manager/bookings/requests")
						.param("status", "PENDING")
						.param("search", suffix)
						.header("Authorization", "Bearer " + fleetManagerToken))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.length()").value(1));
		mockMvc.perform(get("/api/fleet-manager/vehicles/availability")
						.param("search", suffix)
						.header("Authorization", "Bearer " + fleetManagerToken))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.length()").value(1))
				.andExpect(jsonPath("$[0].id").value(vehicleId))
				.andExpect(jsonPath("$[0].vehicle_name").value(vehicleTitle));
		mockMvc.perform(get("/api/fleet-manager/bookings/requests")
						.param("status", "PENDING")
						.param("search", suffix)
						.header("Authorization", "Bearer " + fleetManagerToken))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.length()").value(1))
				.andExpect(jsonPath("$[0].id").value(bookingId))
				.andExpect(jsonPath("$[0].customer_email").value(email))
				.andExpect(jsonPath("$[0].customer_phone").value("9876500000"))
				.andExpect(jsonPath("$[0].vehicle_name").value(vehicleTitle))
				.andExpect(jsonPath("$[0].brand").value("Test Brand"))
				.andExpect(jsonPath("$[0].model").value("Test Model"))
				.andExpect(jsonPath("$[0].registration_number").value("CB-" + suffix))
				.andExpect(jsonPath("$[0].vendor_name").value("Booking Vendor " + suffix))
				.andExpect(jsonPath("$[0].booking_type").value("WITHOUT_DRIVER"))
				.andExpect(jsonPath("$[0].booking_status").value("PENDING"))
				.andExpect(jsonPath("$[0].payment_status").value("PENDING"))
				.andExpect(jsonPath("$[0].pickup_location").value("Test pickup"))
				.andExpect(jsonPath("$[0].return_location").value("Test return"))
				.andExpect(jsonPath("$[0].pickup_date").exists())
				.andExpect(jsonPath("$[0].return_date").exists());
		mockMvc.perform(get("/api/fleet-manager/bookings/requests")
						.param("status", "ALL")
						.param("search", suffix)
						.header("Authorization", "Bearer " + fleetManagerToken))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.length()").value(1));
		mockMvc.perform(get("/api/fleet-manager/bookings/requests")
						.param("status", "WITHOUT_DRIVER")
						.param("search", suffix)
						.header("Authorization", "Bearer " + fleetManagerToken))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.length()").value(1));
		mockMvc.perform(get("/api/fleet-manager/bookings/requests")
						.param("status", "ALL")
						.param("search", suffix)
						.param("pickupFrom", pickup.toLocalDate().toString())
						.param("pickupTo", pickup.toLocalDate().toString())
						.header("Authorization", "Bearer " + fleetManagerToken))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.length()").value(1));
		mockMvc.perform(get("/api/fleet-manager/bookings/requests")
						.param("status", "ALL")
						.param("search", suffix)
						.param("pickupFrom", pickup.plusDays(1).toLocalDate().toString())
						.param("pickupTo", pickup.plusDays(1).toLocalDate().toString())
						.header("Authorization", "Bearer " + fleetManagerToken))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.length()").value(0));
		User secondManager = createDashboardUser(RoleName.FLEET_MANAGER, "Second Manager " + suffix,
				"second-manager-" + suffix + "@example.com", "ACTIVE", true);
		mockMvc.perform(get("/api/fleet-manager/bookings/requests")
						.param("status", "PENDING")
						.param("search", suffix)
						.header("Authorization", "Bearer " + jwtService.generateToken(secondManager.getEmail())))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.length()").value(0));

		mockMvc.perform(get("/api/v1/customer/dashboard")
						.header("Authorization", "Bearer " + token))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.customerName").value("Booking Customer"))
				.andExpect(jsonPath("$.totalBookings").value(1))
				.andExpect(jsonPath("$.upcomingBookings").value(1));

		jdbcTemplate.update("UPDATE bookings SET status = 'ACTIVE' WHERE id = ?", bookingId);
		mockMvc.perform(get("/api/fleet-manager/bookings/requests")
						.param("status", "ACTIVE")
						.param("search", suffix)
						.header("Authorization", "Bearer " + fleetManagerToken))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.length()").value(1))
				.andExpect(jsonPath("$[0].booking_status").value("ACTIVE"));
		jdbcTemplate.update("UPDATE bookings SET status = 'IN_PROGRESS' WHERE id = ?", bookingId);
		mockMvc.perform(get("/api/fleet-manager/bookings/requests")
						.param("status", "ACTIVE")
						.param("search", suffix)
						.header("Authorization", "Bearer " + fleetManagerToken))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.length()").value(1))
				.andExpect(jsonPath("$[0].booking_status").value("IN_PROGRESS"));
		jdbcTemplate.update("UPDATE bookings SET status = 'COMPLETED' WHERE id = ?", bookingId);
		mockMvc.perform(get("/api/fleet-manager/bookings/requests")
						.param("status", "COMPLETED")
						.param("search", suffix)
						.header("Authorization", "Bearer " + fleetManagerToken))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.length()").value(1))
				.andExpect(jsonPath("$[0].booking_status").value("COMPLETED"));
		mockMvc.perform(get("/api/fleet-manager/bookings/requests")
						.param("status", "ALL")
						.param("search", suffix)
						.header("Authorization", "Bearer " + fleetManagerToken))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.length()").value(1))
				.andExpect(jsonPath("$[0].booking_status").value("COMPLETED"));
		mockMvc.perform(get("/api/fleet-manager/bookings/requests")
						.param("status", "PENDING")
						.param("search", suffix)
						.header("Authorization", "Bearer " + fleetManagerToken))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.length()").value(0));
		mockMvc.perform(post("/api/v1/customer/bookings/" + bookingId + "/review")
						.header("Authorization", "Bearer " + token)
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"rating\":5,\"comment\":\"Great trip\"}"))
				.andExpect(status().isNoContent());
		mockMvc.perform(post("/api/v1/customer/bookings/" + bookingId + "/review")
						.header("Authorization", "Bearer " + token)
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"rating\":5,\"comment\":\"Duplicate review\"}"))
				.andExpect(status().isConflict());
		mockMvc.perform(get("/api/v1/customer/booking-history")
						.header("Authorization", "Bearer " + token))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$[0].reviewed").value(true));
	}

	@Test
	void customerCanUploadBothKycDocumentsAndAccessThemWithoutReview() throws Exception {
		String suffix = UUID.randomUUID().toString();
		String email = "customer-kyc-" + suffix + "@example.com";
		Role customerRole = roleRepository.findByName(RoleName.CUSTOMER).orElseThrow();
		User customer = new User();
		customer.setFirstName("Kyc");
		customer.setLastName("Customer");
		customer.setFullName("Kyc Customer");
		customer.setEmail(email);
		customer.setPassword("not-used-by-this-request");
		customer.setRole(RoleName.CUSTOMER);
		customer.setRoles(Set.of(customerRole));
		customer.setActive(true);
		userRepository.saveAndFlush(customer);
		String customerToken = jwtService.generateToken(email);

		byte[] pdf = "%PDF-1.4\ncustomer kyc test".getBytes(StandardCharsets.UTF_8);
		when(customerKycDocumentStorage.store(any())).thenAnswer(invocation -> {
			MockMultipartFile document = invocation.getArgument(0);
			return new CustomerKycDocumentStorage.StoredFile(
					UUID.randomUUID() + ".pdf", document.getOriginalFilename(), "application/pdf");
		});
		Path storedDocument = Files.write(tempDir.resolve("customer-kyc.pdf"), pdf);
		when(customerKycDocumentStorage.resolve(anyString())).thenReturn(storedDocument);

		var application = Map.of("documentCategory", "DRIVING_LICENSE", "documentType", "DRIVING_LICENSE");
		MockMultipartFile applicationPart = new MockMultipartFile(
				"application", "", MediaType.APPLICATION_JSON_VALUE, objectMapper.writeValueAsBytes(application));
		mockMvc.perform(multipart("/api/v1/customer/kyc")
						.file(applicationPart)
						.file(new MockMultipartFile("document", "license.pdf", "application/pdf", pdf))
						.header("Authorization", "Bearer " + customerToken))
				.andExpect(status().isOk());
		var governmentIdApplication = Map.of(
				"documentCategory", "GOVERNMENT_ID", "documentType", "NATIONAL_ID");
		MockMultipartFile governmentIdPart = new MockMultipartFile(
				"application", "", MediaType.APPLICATION_JSON_VALUE,
				objectMapper.writeValueAsBytes(governmentIdApplication));
		mockMvc.perform(multipart("/api/v1/customer/kyc")
						.file(governmentIdPart)
						.file(new MockMultipartFile("document", "government-id.pdf", "application/pdf", pdf))
						.header("Authorization", "Bearer " + customerToken))
				.andExpect(status().isOk());
		mockMvc.perform(get("/api/v1/customer/kyc")
						.header("Authorization", "Bearer " + customerToken))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.length()").value(2))
				.andExpect(jsonPath("$[0].documentcategory").value("GOVERNMENT_ID"))
				.andExpect(jsonPath("$[0].documentoriginalname").value("government-id.pdf"))
				.andExpect(jsonPath("$[1].documentcategory").value("DRIVING_LICENSE"))
				.andExpect(jsonPath("$[1].documentoriginalname").value("license.pdf"))
				.andExpect(jsonPath("$[0].status").value("UPLOADED"))
				.andExpect(jsonPath("$[0].hasdocument").value(true))
				.andExpect(jsonPath("$[1].status").value("UPLOADED"));

		String adminEmail = "kyc-review-" + suffix + "@example.com";
		Role adminRole = roleRepository.findByName(RoleName.ADMIN).orElseThrow();
		User admin = new User();
		admin.setFirstName("Kyc");
		admin.setLastName("Admin");
		admin.setFullName("Kyc Admin");
		admin.setEmail(adminEmail);
		admin.setPassword("not-used-by-this-request");
		admin.setRole(RoleName.ADMIN);
		admin.setRoles(Set.of(adminRole));
		admin.setActive(true);
		userRepository.saveAndFlush(admin);
		String adminToken = jwtService.generateToken(adminEmail);

		mockMvc.perform(get("/api/admin/kyc")
						.header("Authorization", "Bearer " + adminToken))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.length()").value(2))
				.andExpect(jsonPath("$[0].document_category").value("GOVERNMENT_ID"))
				.andExpect(jsonPath("$[0].has_document").value(true))
				.andExpect(jsonPath("$[1].document_category").value("DRIVING_LICENSE"))
				.andExpect(jsonPath("$[1].has_document").value(true));

		mockMvc.perform(get("/api/admin/customers/" + customer.getId() + "/kyc/document")
						.header("Authorization", "Bearer " + customerToken))
				.andExpect(status().isForbidden());

		mockMvc.perform(get("/api/admin/customers/" + customer.getId() + "/kyc/document")
						.header("Authorization", "Bearer " + adminToken))
				.andExpect(status().isOk())
				.andExpect(content().contentType(MediaType.APPLICATION_PDF))
				.andExpect(content().bytes(pdf));
		mockMvc.perform(get("/api/admin/customers/" + customer.getId() + "/kyc/GOVERNMENT_ID/document")
						.header("Authorization", "Bearer " + adminToken))
				.andExpect(status().isOk())
				.andExpect(content().contentType(MediaType.APPLICATION_PDF))
				.andExpect(content().bytes(pdf));
		mockMvc.perform(get("/api/v1/customer/kyc/GOVERNMENT_ID/document")
						.header("Authorization", "Bearer " + customerToken))
				.andExpect(status().isOk())
				.andExpect(content().contentType(MediaType.APPLICATION_PDF))
				.andExpect(content().bytes(pdf));
		User otherCustomer = createDashboardUser(RoleName.CUSTOMER, "Other KYC Customer",
				"other-kyc-" + suffix + "@example.com", "APPROVED", true);
		mockMvc.perform(get("/api/v1/customer/kyc/GOVERNMENT_ID/document")
						.header("Authorization", "Bearer " + jwtService.generateToken(otherCustomer.getEmail())))
				.andExpect(status().isNotFound());
		mockMvc.perform(get("/api/v1/customer/kyc/SELFIE/document")
						.header("Authorization", "Bearer " + customerToken))
				.andExpect(status().isBadRequest());
		mockMvc.perform(get("/api/admin/customers/" + customer.getId() + "/kyc/SELFIE/document")
						.header("Authorization", "Bearer " + adminToken))
				.andExpect(status().isBadRequest());
		mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch(
						"/api/admin/kyc/1/status")
						.header("Authorization", "Bearer " + adminToken)
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"status\":\"VERIFIED\"}"))
				.andExpect(status().isNotFound());
	}

	@Test
	void fleetManagerCanReadOnlyAccessDocumentsForAuthorizedWithoutDriverBooking() throws Exception {
		String suffix = UUID.randomUUID().toString();
		User manager = createDashboardUser(RoleName.FLEET_MANAGER, "Document Manager",
				"document-manager-" + suffix + "@example.com", "ACTIVE", true);
		User otherManager = createDashboardUser(RoleName.FLEET_MANAGER, "Other Document Manager",
				"other-document-manager-" + suffix + "@example.com", "ACTIVE", true);
		User vendor = createDashboardUser(RoleName.VENDOR, "Document Vendor",
				"document-vendor-" + suffix + "@example.com", "APPROVED", true);
		User customer = createDashboardUser(RoleName.CUSTOMER, "Document Customer",
				"document-customer-" + suffix + "@example.com", "APPROVED", true);
		jdbcTemplate.update("""
				INSERT INTO vehicles (vendor_id, title, brand, model, registration_number, category,
				                      city, location, daily_rate, availability_status, approval_status)
				VALUES (?, ?, 'Test Brand', 'Test Model', ?, 'Cars', 'Bengaluru', 'Test pickup',
				        1800, 'AVAILABLE', 'APPROVED')
				""", vendor.getId(), "Document vehicle " + suffix, "DOC-" + suffix.substring(0, 8));
		Long vehicleId = jdbcTemplate.queryForObject(
				"SELECT id FROM vehicles WHERE title = ?", Long.class, "Document vehicle " + suffix);
		jdbcTemplate.update("INSERT INTO fleet_manager_vehicle_access (fleet_manager_id, vehicle_id) VALUES (?, ?)",
				manager.getId(), vehicleId);
		java.time.LocalDateTime pickup = java.time.LocalDateTime.now().plusDays(2).withSecond(0).withNano(0);
		Long withDriverBookingId = createDashboardBooking(customer, vehicleId, "WITH_DRIVER", pickup,
				pickup.plusDays(2), "with-driver-documents-" + suffix);
		Long withoutDriverBookingId = createDashboardBooking(customer, vehicleId, "WITHOUT_DRIVER",
				pickup.plusDays(3), pickup.plusDays(5), "without-driver-documents-" + suffix);

		byte[] pdf = "%PDF-1.4\nfleet manager customer document".getBytes(StandardCharsets.UTF_8);
		Path storedDocument = Files.write(tempDir.resolve("fleet-manager-government-id.pdf"), pdf);
		when(customerKycDocumentStorage.resolve("fleet-manager-government-id.pdf")).thenReturn(storedDocument);
		jdbcTemplate.update("""
				INSERT INTO customer_kyc_documents (
					customer_id, document_category, document_type, status, document_storage_key,
					document_original_name, document_content_type
				) VALUES (?, 'GOVERNMENT_ID', 'NATIONAL_ID', 'UPLOADED',
				          'fleet-manager-government-id.pdf', 'government-id.pdf', 'application/pdf')
				""", customer.getId());

		String managerToken = "Bearer " + jwtService.generateToken(manager.getEmail());
		mockMvc.perform(get("/api/fleet-manager/bookings/" + withoutDriverBookingId + "/customer-documents")
						.header("Authorization", managerToken))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.length()").value(2))
				.andExpect(jsonPath("$[0].document_name").value("Aadhaar / Government ID"))
				.andExpect(jsonPath("$[0].upload_status").value("Uploaded"))
				.andExpect(jsonPath("$[0].document_original_name").value("government-id.pdf"))
				.andExpect(jsonPath("$[1].document_name").value("Driving Licence"))
				.andExpect(jsonPath("$[1].upload_status").value("Not Uploaded"));

		mockMvc.perform(get("/api/fleet-manager/bookings/" + withoutDriverBookingId
						+ "/customer-documents/GOVERNMENT_ID/view")
						.header("Authorization", managerToken))
				.andExpect(status().isOk())
				.andExpect(content().contentType(MediaType.APPLICATION_PDF))
				.andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
						.string("Content-Disposition", org.hamcrest.Matchers.containsString("inline")))
				.andExpect(content().bytes(pdf));
		mockMvc.perform(get("/api/fleet-manager/bookings/" + withoutDriverBookingId
						+ "/customer-documents/GOVERNMENT_ID/download")
						.header("Authorization", managerToken))
				.andExpect(status().isOk())
				.andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
						.string("Content-Disposition", org.hamcrest.Matchers.containsString("attachment")))
				.andExpect(content().bytes(pdf));
		mockMvc.perform(get("/api/fleet-manager/bookings/" + withoutDriverBookingId
						+ "/customer-documents/DRIVING_LICENSE/view")
						.header("Authorization", managerToken))
				.andExpect(status().isNotFound());
		mockMvc.perform(get("/api/fleet-manager/bookings/" + withDriverBookingId + "/customer-documents")
						.header("Authorization", managerToken))
				.andExpect(status().isNotFound());
		mockMvc.perform(get("/api/fleet-manager/bookings/" + withDriverBookingId
						+ "/customer-documents/GOVERNMENT_ID/view")
						.header("Authorization", managerToken))
				.andExpect(status().isNotFound());
		mockMvc.perform(get("/api/fleet-manager/bookings/" + withDriverBookingId
						+ "/customer-documents/GOVERNMENT_ID/download")
						.header("Authorization", managerToken))
				.andExpect(status().isNotFound());
		mockMvc.perform(get("/api/fleet-manager/bookings/" + withoutDriverBookingId + "/customer-documents")
						.header("Authorization", "Bearer " + jwtService.generateToken(otherManager.getEmail())))
				.andExpect(status().isNotFound());
	}

	@Test
	void approvedVendorCanLoadRealDashboardAndVehicleList() throws Exception {
		String email = "approved-" + UUID.randomUUID() + "@example.com";
		Role vendorRole = roleRepository.findByName(RoleName.VENDOR).orElseThrow();
		User vendor = new User();
		vendor.setFirstName("Approved");
		vendor.setLastName("Vendor");
		vendor.setFullName("Approved Vendor");
		vendor.setEmail(email);
		vendor.setPassword("not-used-by-this-request");
		vendor.setRole(RoleName.VENDOR);
		vendor.setRoles(Set.of(vendorRole));
		vendor.setApprovalStatus("APPROVED");
		vendor.setActive(true);
		userRepository.saveAndFlush(vendor);
		String token = jwtService.generateToken(email);

		mockMvc.perform(get("/api/vendor/dashboard").header("Authorization", "Bearer " + token))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.total_vehicles").value(0))
				.andExpect(jsonPath("$.monthlyEarnings").isArray());

		mockMvc.perform(get("/api/vendor/vehicles").header("Authorization", "Bearer " + token))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$").isArray())
				.andExpect(jsonPath("$.length()").value(0));
	}

	@Test
	void vehicleApprovalGrantsVendorDefaultAndSynchronizesExistingVehicles() throws Exception {
		String suffix = UUID.randomUUID().toString();
		String email = "fleet-catalog-" + suffix + "@example.com";
		Role fleetManagerRole = roleRepository.findByName(RoleName.FLEET_MANAGER).orElseThrow();
		User fleetManager = new User();
		fleetManager.setFirstName("Fleet");
		fleetManager.setLastName("Catalog");
		fleetManager.setFullName("Fleet Catalog");
		fleetManager.setEmail(email);
		fleetManager.setPassword("not-used-by-this-request");
		fleetManager.setRole(RoleName.FLEET_MANAGER);
		fleetManager.setRoles(Set.of(fleetManagerRole));
		fleetManager.setApprovalStatus("ACTIVE");
		fleetManager.setActive(true);
		userRepository.saveAndFlush(fleetManager);

		String titlePrefix = "Fleet Catalog " + suffix.substring(0, 8);
		User vendor = createDashboardUser(RoleName.VENDOR, "Fleet Catalog Vendor",
				"fleet-catalog-vendor-" + suffix + "@example.com", "APPROVED", true);
		User admin = createDashboardUser(RoleName.ADMIN, "Fleet Catalog Admin",
				"fleet-catalog-admin-" + suffix + "@example.com", "APPROVED", true);
		jdbcTemplate.update("""
				INSERT INTO vehicles (vendor_id, title, brand, model, registration_number, category,
				                      daily_rate, availability_status, approval_status)
				VALUES (?, ?, 'Catalog Brand', 'Catalog Model', ?, 'Cars', 2500, 'UNAVAILABLE', 'PENDING')
				""", vendor.getId(), titlePrefix + " A", "CAT-" + suffix.substring(0, 8) + "-A");
		Long firstVehicleId = jdbcTemplate.queryForObject(
				"SELECT id FROM vehicles WHERE title = ?", Long.class, titlePrefix + " A");
		jdbcTemplate.update("""
				INSERT INTO vehicles (vendor_id, title, brand, model, registration_number, category,
				                      daily_rate, availability_status, approval_status)
				VALUES (?, ?, 'Catalog Brand', 'Catalog Model', ?, 'Cars', 3000, 'AVAILABLE', 'APPROVED')
				""", vendor.getId(), titlePrefix + " B", "CAT-" + suffix.substring(0, 8) + "-B");

		String token = jwtService.generateToken(email);
		String adminToken = jwtService.generateToken(admin.getEmail());
		String defaultPath = "/api/admin/fleet-manager-access/" + fleetManager.getId() + "/vendors/" + vendor.getId();
		mockMvc.perform(put(defaultPath).header("Authorization", "Bearer " + token))
				.andExpect(status().isForbidden());
		mockMvc.perform(put(defaultPath).header("Authorization", "Bearer " + adminToken))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.vehiclesGranted").value(1));
		mockMvc.perform(put(defaultPath).header("Authorization", "Bearer " + adminToken))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.vehiclesGranted").value(0));
		mockMvc.perform(get("/api/fleet-manager/vehicles/catalog")
						.param("search", titlePrefix)
						.param("category", "Cars")
						.param("status", "available")
						.param("page", "0")
						.param("size", "1")
						.header("Authorization", "Bearer " + token))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.totalElements").value(1));
		mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch(
						"/api/admin/vehicles/" + firstVehicleId + "/status")
						.header("Authorization", "Bearer " + jwtService.generateToken(admin.getEmail()))
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"status\":\"APPROVED\"}"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.fleetAssignmentStatus").value("ASSIGNED"));
		User otherManager = createDashboardUser(RoleName.FLEET_MANAGER, "Unrelated Vehicle Manager",
				"other-vehicle-" + suffix + "@example.com", "ACTIVE", true);
		mockMvc.perform(get("/api/fleet-manager/vehicles/catalog/" + firstVehicleId + "/media")
						.header("Authorization", "Bearer " + jwtService.generateToken(otherManager.getEmail())))
				.andExpect(status().isNotFound());
		mockMvc.perform(get("/api/fleet-manager/vehicles/catalog")
						.param("search", titlePrefix)
						.param("category", "Cars")
						.param("status", "available")
						.param("page", "0")
						.param("size", "1")
						.header("Authorization", "Bearer " + token))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.items.length()").value(1))
				.andExpect(jsonPath("$.items[0].vehicle_name").value(titlePrefix + " A"))
				.andExpect(jsonPath("$.totalElements").value(2))
				.andExpect(jsonPath("$.totalPages").value(2))
				.andExpect(jsonPath("$.hasNext").value(true));

		mockMvc.perform(get("/api/fleet-manager/vehicles/" + firstVehicleId)
						.header("Authorization", "Bearer " + token))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.vehicle_name").value(titlePrefix + " A"))
				.andExpect(jsonPath("$.vendor_name").value("Fleet Catalog Vendor"))
				.andExpect(jsonPath("$.daily_rate").value(2500));

		mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put(
						"/api/fleet-manager/vehicles/" + firstVehicleId + "/operational-status")
						.header("Authorization", "Bearer " + token)
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"status\":\"INACTIVE\"}"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.stored_operational_status").value("INACTIVE"));
	}

	@Test
	void fleetManagerCatalogShowsApprovedDriversForItsAuthorizedVehicleCategories() throws Exception {
		String suffix = UUID.randomUUID().toString().substring(0, 8);
		String managerEmail = "fleet-driver-catalog-" + suffix + "@example.com";
		Role fleetManagerRole = roleRepository.findByName(RoleName.FLEET_MANAGER).orElseThrow();
		User fleetManager = new User();
		fleetManager.setFirstName("Fleet");
		fleetManager.setLastName("Driver Catalog");
		fleetManager.setFullName("Fleet Driver Catalog");
		fleetManager.setEmail(managerEmail);
		fleetManager.setPassword("not-used-by-this-request");
		fleetManager.setRole(RoleName.FLEET_MANAGER);
		fleetManager.setRoles(Set.of(fleetManagerRole));
		fleetManager.setApprovalStatus("ACTIVE");
		fleetManager.setActive(true);
		userRepository.saveAndFlush(fleetManager);
		User vendor = createDashboardUser(RoleName.VENDOR, "Driver Catalog Vendor",
				"driver-catalog-vendor-" + suffix + "@example.com", "APPROVED", true);
		jdbcTemplate.update("""
				INSERT INTO vehicles (vendor_id, title, name, category, daily_rate, availability_status, approval_status)
				VALUES (?, 'Driver Catalog Vehicle', 'Driver Catalog Vehicle', 'Cars', 1800, 'AVAILABLE', 'APPROVED')
				""", vendor.getId());
		Long fleetVehicleId = jdbcTemplate.queryForObject(
				"SELECT id FROM vehicles WHERE title = 'Driver Catalog Vehicle' AND vendor_id = ?",
				Long.class, vendor.getId());
		jdbcTemplate.update("""
				INSERT INTO fleet_manager_vehicle_access (fleet_manager_id, vehicle_id) VALUES (?, ?)
				""", fleetManager.getId(), fleetVehicleId);

		Role driverRole = roleRepository.findByName(RoleName.DRIVER).orElseThrow();
		User admin = createDashboardUser(RoleName.ADMIN, "Driver Catalog Admin",
				"driver-catalog-admin-" + suffix + "@example.com", "APPROVED", true);
		Long firstDriverId = null;
		Long pendingDriverId = null;
		for (int index = 0; index < 3; index++) {
			String name = "Catalog Driver " + suffix + " " + (char) ('A' + index);
			String email = "driver-catalog-" + suffix + "-" + index + "@example.com";
			String licenseNumber = "DL" + suffix + index;
			String licenseKey = "license-" + suffix + "-" + index;
			String identityKey = "identity-" + suffix + "-" + index;
			String photoKey = index == 0 ? "photo-" + suffix : null;

			User driver = new User();
			driver.setFirstName("Catalog");
			driver.setLastName("Driver " + index);
			driver.setFullName(name);
			driver.setEmail(email);
			driver.setPhone("987654321" + index);
			driver.setPassword("not-used-by-this-request");
			driver.setRole(RoleName.DRIVER);
			driver.setRoles(Set.of(driverRole));
			driver.setApprovalStatus(index < 2 ? "APPROVED" : "PENDING");
			driver.setActive(index < 2);
			userRepository.saveAndFlush(driver);
			if (index == 0) firstDriverId = driver.getId();
			if (index == 2) pendingDriverId = driver.getId();

			jdbcTemplate.update("""
					INSERT INTO driver_applications (
						user_id, application_number, date_of_birth, address, city, state, pincode,
						license_number, license_expiry_date, experience_years, vehicle_categories,
						license_storage_key, license_original_name, license_content_type,
						identity_storage_key, identity_original_name, identity_content_type,
						profile_photo_storage_key, profile_photo_original_name, profile_photo_content_type,
						terms_accepted, driver_policies_accepted
					) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, TRUE, TRUE)
					""", driver.getId(), "SRD-" + suffix + index, java.time.LocalDate.of(1990, 1, 2),
					"12 Driver Test Street", "Bengaluru", "Karnataka", "560001", licenseNumber,
					java.time.LocalDate.now().plusYears(5), 10 + index,
					index == 0 ? "Cars, Passenger Vehicles" : "Cars",
					licenseKey, "license.pdf", "application/pdf",
					identityKey, "identity.pdf", "application/pdf",
					photoKey, index == 0 ? "profile.png" : null, index == 0 ? "image/png" : null);
		}

		String token = jwtService.generateToken(managerEmail);
		mockMvc.perform(get("/api/fleet-manager/drivers/catalog")
						.param("search", "Catalog Driver " + suffix)
						.param("category", "Cars")
						.param("city", "Bengaluru")
						.param("state", "Karnataka")
						.param("page", "0")
						.param("size", "1")
						.header("Authorization", "Bearer " + token))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.items.length()").value(1))
				.andExpect(jsonPath("$.items[0].full_name").value("Catalog Driver " + suffix + " A"))
				.andExpect(jsonPath("$.items[0].mobile_number").value("9876543210"))
				.andExpect(jsonPath("$.items[0].date_of_birth").value("1990-01-02"))
				.andExpect(jsonPath("$.items[0].address").value("12 Driver Test Street"))
				.andExpect(jsonPath("$.items[0].driving_experience_years").value(10))
				.andExpect(jsonPath("$.items[0].profile_photo_available").value(true))
				.andExpect(jsonPath("$.items[0].approval_status").value("APPROVED"))
				.andExpect(jsonPath("$.items[0].availability").value("AVAILABLE"))
				.andExpect(jsonPath("$.items[0].current_vehicle").doesNotExist())
				.andExpect(jsonPath("$.totalElements").value(2))
				.andExpect(jsonPath("$.totalPages").value(2));

		mockMvc.perform(get("/api/fleet-manager/drivers/catalog")
						.param("search", "Catalog Driver " + suffix)
						.param("category", "Cars")
						.param("city", "Bengaluru")
						.param("state", "Karnataka")
						.param("page", "1")
						.param("size", "1")
						.header("Authorization", "Bearer " + token))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.items[0].full_name").value("Catalog Driver " + suffix + " B"));

		mockMvc.perform(get("/api/fleet-manager/drivers/catalog/" + firstDriverId)
						.header("Authorization", "Bearer " + token))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.email").value("driver-catalog-" + suffix + "-0@example.com"))
				.andExpect(jsonPath("$.license_number").value("DL" + suffix + "0"))
				.andExpect(jsonPath("$.vehicle_categories").value("Cars, Passenger Vehicles"));

		mockMvc.perform(get("/api/fleet-manager/drivers/catalog/" + pendingDriverId + "/documents/LICENSE")
						.header("Authorization", "Bearer " + token))
				.andExpect(status().isForbidden());

		mockMvc.perform(get("/api/fleet-manager/drivers/catalog")
						.param("search", "Catalog Driver " + suffix + " C")
						.header("Authorization", "Bearer " + token))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.totalElements").value(0));
		mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch(
						"/api/admin/users/DRIVER/" + pendingDriverId + "/status")
						.header("Authorization", "Bearer " + jwtService.generateToken(admin.getEmail()))
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"status\":\"APPROVED\"}"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("APPROVED"));
		mockMvc.perform(get("/api/fleet-manager/drivers/catalog")
						.param("search", "Catalog Driver " + suffix + " C")
						.header("Authorization", "Bearer " + token))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.totalElements").value(1));
		mockMvc.perform(get("/api/fleet-manager/drivers/catalog/" + pendingDriverId)
						.header("Authorization", "Bearer " + token))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.approval_status").value("APPROVED"));
		mockMvc.perform(get("/api/fleet-manager/drivers/catalog/" + pendingDriverId + "/documents/LICENSE")
						.header("Authorization", "Bearer " + token))
				.andExpect(status().isNotFound());
		jdbcTemplate.update("UPDATE users SET is_active = FALSE WHERE id = ?", pendingDriverId);
		mockMvc.perform(get("/api/fleet-manager/drivers/catalog/" + pendingDriverId)
						.header("Authorization", "Bearer " + token))
				.andExpect(status().isNotFound());

		mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put(
						"/api/fleet-manager/drivers/catalog/" + firstDriverId)
						.header("Authorization", "Bearer " + token))
				.andExpect(status().isMethodNotAllowed());
		mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete(
						"/api/fleet-manager/drivers/catalog/" + firstDriverId)
						.header("Authorization", "Bearer " + token))
				.andExpect(status().isMethodNotAllowed());
	}

	@Test
	void fleetManagerDashboardReadsItsAuthorizedOperationalPool() throws Exception {
		String suffix = UUID.randomUUID().toString().substring(0, 8);
		User fleetManager = createDashboardUser(RoleName.FLEET_MANAGER, "Dashboard Manager",
				"dashboard-manager-" + suffix + "@example.com", "ACTIVE", true);
		User firstVendor = createDashboardUser(RoleName.VENDOR, "Dashboard Vendor A",
				"dashboard-vendor-a-" + suffix + "@example.com", "APPROVED", true);
		User secondVendor = createDashboardUser(RoleName.VENDOR, "Dashboard Vendor B",
				"dashboard-vendor-b-" + suffix + "@example.com", "APPROVED", true);
		User customer = createDashboardUser(RoleName.CUSTOMER, "Dashboard Customer",
				"dashboard-customer-" + suffix + "@example.com", "APPROVED", true);
		User assignedDriver = createDashboardUser(RoleName.DRIVER, "Dashboard Assigned Driver",
				"dashboard-assigned-driver-" + suffix + "@example.com", "APPROVED", true);
		User availableDriver = createDashboardUser(RoleName.DRIVER, "Dashboard Available Driver",
				"dashboard-available-driver-" + suffix + "@example.com", "APPROVED", true);
		java.time.LocalDateTime now = java.time.LocalDateTime.now();
		String vehiclePrefix = "Dashboard Vehicle " + suffix;
		String[] vehicleTitles = {
				vehiclePrefix + " Available",
				vehiclePrefix + " Confirmed",
				vehiclePrefix + " Active",
				vehiclePrefix + " Maintenance",
				vehiclePrefix + " Scheduled"
		};
		for (int index = 0; index < vehicleTitles.length; index++) {
			jdbcTemplate.update("""
					INSERT INTO vehicles (vendor_id, title, name, brand, model, registration_number, category,
					                      daily_rate, availability_status, approval_status)
					VALUES (?, ?, ?, 'Dashboard Brand', 'Model', ?, 'Cars', 1800, 'AVAILABLE', 'APPROVED')
					""", index % 2 == 0 ? firstVendor.getId() : secondVendor.getId(),
					vehicleTitles[index], vehicleTitles[index],
					"DB-" + suffix + "-" + index);
		}
		Long availableVehicleId = dashboardVehicleId(vehicleTitles[0]);
		Long confirmedVehicleId = dashboardVehicleId(vehicleTitles[1]);
		Long activeVehicleId = dashboardVehicleId(vehicleTitles[2]);
		Long maintenanceVehicleId = dashboardVehicleId(vehicleTitles[3]);
		Long scheduledVehicleId = dashboardVehicleId(vehicleTitles[4]);

		addDashboardDriverApplication(assignedDriver, suffix + "-assigned");
		addDashboardDriverApplication(availableDriver, suffix + "-available");
		for (String title : vehicleTitles) {
			jdbcTemplate.update("INSERT INTO fleet_manager_vehicle_access (fleet_manager_id, vehicle_id) VALUES (?, ?)",
					fleetManager.getId(), dashboardVehicleId(title));
		}
		for (User driver : java.util.List.of(assignedDriver, availableDriver)) {
			jdbcTemplate.update("INSERT INTO fleet_manager_driver_access (fleet_manager_id, driver_id) VALUES (?, ?)",
					fleetManager.getId(), driver.getId());
		}

		jdbcTemplate.update("""
				INSERT INTO bookings (customer_id, vehicle_id, booking_type, pickup_date, return_date,
				                      pickup_location, status, amount)
				VALUES (?, ?, 'SELF_DRIVE', ?, ?, 'Dashboard test location', 'CONFIRMED', 1800)
				""", customer.getId(), confirmedVehicleId, now.minusHours(1), now.plusHours(4));
		Long confirmedBookingId = jdbcTemplate.queryForObject("""
				SELECT id FROM bookings WHERE vehicle_id = ? AND status = 'CONFIRMED'
				  AND pickup_location = 'Dashboard test location'
				""", Long.class, confirmedVehicleId);
		jdbcTemplate.update("""
				INSERT INTO bookings (customer_id, vehicle_id, booking_type, pickup_date, return_date,
				                      pickup_location, status, amount)
				VALUES (?, ?, 'SELF_DRIVE', ?, ?, 'Dashboard active rental', 'ACTIVE', 2200)
				""", customer.getId(), activeVehicleId, now.minusHours(1), now.plusHours(12));
		Long activeBookingId = jdbcTemplate.queryForObject("""
				SELECT id FROM bookings WHERE vehicle_id = ? AND status = 'ACTIVE'
				  AND pickup_location = 'Dashboard active rental'
				""", Long.class, activeVehicleId);

		jdbcTemplate.update("""
				INSERT INTO fleet_vehicle_assignments (
					fleet_manager_id, vehicle_id, driver_id, booking_id, start_at, end_at,
					location, purpose, status
				) VALUES (?, ?, ?, ?, ?, ?, 'Dashboard location', 'Integration test', 'IN_PROGRESS')
				""", fleetManager.getId(), activeVehicleId, assignedDriver.getId(), activeBookingId,
				now.minusHours(1), now.plusHours(12));
		jdbcTemplate.update("""
				INSERT INTO fleet_maintenance_records (
					fleet_manager_id, vehicle_id, maintenance_type, description, scheduled_at, status
				) VALUES (?, ?, 'Inspection', 'Active dashboard maintenance', ?, 'IN_PROGRESS')
				""", fleetManager.getId(), maintenanceVehicleId, now.minusHours(1));
		jdbcTemplate.update("""
				INSERT INTO fleet_maintenance_records (
					fleet_manager_id, vehicle_id, maintenance_type, description, scheduled_at, status
				) VALUES (?, ?, 'Service', 'Upcoming dashboard maintenance', ?, 'SCHEDULED')
				""", fleetManager.getId(), scheduledVehicleId, now.plusDays(1));
		jdbcTemplate.update("""
				INSERT INTO fleet_maintenance_requests (
					fleet_manager_id, vehicle_id, reported_by, description, priority, status
				) VALUES (?, ?, ?, 'Dashboard open maintenance request', 'HIGH', 'OPEN')
				""", fleetManager.getId(), maintenanceVehicleId, fleetManager.getId());

		String token = jwtService.generateToken(fleetManager.getEmail());
		String response = mockMvc.perform(get("/api/fleet-manager/dashboard/summary")
						.header("Authorization", "Bearer " + token))
				.andExpect(status().isOk())
				.andReturn().getResponse().getContentAsString();
		com.fasterxml.jackson.databind.JsonNode dashboard = objectMapper.readTree(response);

		org.junit.jupiter.api.Assertions.assertTrue(dashboard.path("total_vehicles").asLong() >= vehicleTitles.length);
		org.junit.jupiter.api.Assertions.assertTrue(dashboard.path("confirmed_bookings").asLong() >= 1);
		org.junit.jupiter.api.Assertions.assertEquals(0, dashboard.path("pending_driver_assignments").asLong());
		org.junit.jupiter.api.Assertions.assertTrue(dashboard.path("vehicles_on_rent").asLong() >= 1);
		org.junit.jupiter.api.Assertions.assertTrue(dashboard.path("vehicles_under_maintenance").asLong() >= 1);
		org.junit.jupiter.api.Assertions.assertTrue(dashboard.path("available_vehicles").asLong() >= 1);
		org.junit.jupiter.api.Assertions.assertTrue(dashboard.path("available_drivers").asLong() >= 1);
		org.junit.jupiter.api.Assertions.assertTrue(dashboard.path("total_drivers").asLong() >= 2);
		org.junit.jupiter.api.Assertions.assertTrue(dashboard.path("pending_maintenance_requests").asLong() >= 1);
		org.junit.jupiter.api.Assertions.assertTrue(dashboard.path("monthlyUtilization").size() > 0);
		org.junit.jupiter.api.Assertions.assertTrue(dashboard.path("availabilityBreakdown").size() > 0);
		org.junit.jupiter.api.Assertions.assertTrue(dashboard.path("bookingStatus").size() > 0);

		com.fasterxml.jackson.databind.JsonNode confirmedBooking = findDashboardRow(
				dashboard.path("confirmedBookings"), "booking_id", confirmedBookingId);
		org.junit.jupiter.api.Assertions.assertNotNull(confirmedBooking);
		org.junit.jupiter.api.Assertions.assertEquals("NOT_ASSIGNED", confirmedBooking.path("assignment_status").asText());
		org.junit.jupiter.api.Assertions.assertNotNull(findDashboardRow(
				dashboard.path("recentAssignments"), "booking_id", activeBookingId));
		org.junit.jupiter.api.Assertions.assertNotNull(findDashboardRow(
				dashboard.path("activeRentals"), "booking_id", activeBookingId));
		org.junit.jupiter.api.Assertions.assertNotNull(findDashboardRow(
				dashboard.path("upcomingVehicleReturns"), "booking_id", activeBookingId));
		org.junit.jupiter.api.Assertions.assertTrue(dashboard.path("upcomingMaintenance")
				.findValuesAsText("vehicle_name").contains(vehicleTitles[4]));

		mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put(
						"/api/fleet-manager/vehicles/" + confirmedVehicleId + "/operational-status")
						.header("Authorization", "Bearer " + token)
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"status\":\"INACTIVE\"}"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.stored_operational_status").value("INACTIVE"));
	}

	@Test
	void fleetManagerBookingAssignmentRequiresVehicleGrant() throws Exception {
		String suffix = UUID.randomUUID().toString().substring(0, 8);
		User fleetManager = createDashboardUser(RoleName.FLEET_MANAGER, "Booking Manager",
				"booking-manager-" + suffix + "@example.com", "ACTIVE", true);
		User unauthorizedManager = createDashboardUser(RoleName.FLEET_MANAGER, "Other Booking Manager",
				"other-booking-manager-" + suffix + "@example.com", "ACTIVE", true);
		User vendor = createDashboardUser(RoleName.VENDOR, "Booking Vendor",
				"booking-vendor-" + suffix + "@example.com", "APPROVED", true);
		User customer = createDashboardUser(RoleName.CUSTOMER, "Booking Customer " + suffix,
				"booking-customer-" + suffix + "@example.com", "APPROVED", true);
		User firstDriver = createDashboardUser(RoleName.DRIVER, "Booking Driver A",
				"booking-driver-a-" + suffix + "@example.com", "PENDING", false);
		User secondDriver = createDashboardUser(RoleName.DRIVER, "Booking Driver B",
				"booking-driver-b-" + suffix + "@example.com", "PENDING", false);
		addDashboardDriverApplication(firstDriver, suffix + "-booking-a");
		addDashboardDriverApplication(secondDriver, suffix + "-booking-b");
		User admin = createDashboardUser(RoleName.ADMIN, "Roster Admin",
				"roster-admin-" + suffix + "@example.com", "APPROVED", true);
		String adminToken = jwtService.generateToken(admin.getEmail());
		String access = "/api/admin/fleet-manager-access/" + fleetManager.getId();
		for (User driver : java.util.List.of(firstDriver, secondDriver)) {
			mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch(
							"/api/admin/users/DRIVER/" + driver.getId() + "/status")
							.header("Authorization", "Bearer " + adminToken)
							.contentType(MediaType.APPLICATION_JSON)
							.content(objectMapper.writeValueAsBytes(Map.of("status", "APPROVED"))))
					.andExpect(status().isOk())
					.andExpect(jsonPath("$.fleetAssignmentStatus").value("AVAILABLE_DRIVER_POOL"));
		}

		String[] vehicleTitles = {
				"Booking Vehicle " + suffix + " A",
				"Booking Vehicle " + suffix + " B",
				"Booking Vehicle " + suffix + " C"
		};
		for (int index = 0; index < vehicleTitles.length; index++) {
			jdbcTemplate.update("""
					INSERT INTO vehicles (vendor_id, title, name, brand, model, registration_number,
					                      category, daily_rate, with_driver_rate, availability_status, approval_status)
					VALUES (?, ?, ?, 'Booking Brand', 'Model', ?, 'Cars', 1800, 2200, 'AVAILABLE', 'APPROVED')
					""", vendor.getId(), vehicleTitles[index], vehicleTitles[index],
					"BK-" + suffix + "-" + index);
		}
		Long firstVehicleId = dashboardVehicleId(vehicleTitles[0]);
		Long secondVehicleId = dashboardVehicleId(vehicleTitles[1]);
		for (String title : vehicleTitles) {
			mockMvc.perform(post(access + "/vehicles/" + dashboardVehicleId(title))
							.header("Authorization", "Bearer " + adminToken))
					.andExpect(status().isNoContent());
		}

		java.time.LocalDateTime pickup = java.time.LocalDateTime.now().plusDays(2)
				.withHour(10).withMinute(0).withSecond(0).withNano(0);
		java.time.LocalDateTime returned = pickup.plusDays(1);
		mockMvc.perform(post("/api/v1/bookings")
						.header("Authorization", "Bearer " + jwtService.generateToken(customer.getEmail()))
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsBytes(Map.of(
								"vehicleId", firstVehicleId, "bookingType", "WITH_DRIVER",
								"pickupDate", pickup.toString(), "returnDate", returned.toString(),
								"pickupLocation", "Test pickup", "returnLocation", "Test return"))))
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.status").value("PENDING"));
		Long confirmBookingId = jdbcTemplate.queryForObject(
				"SELECT id FROM bookings WHERE customer_id = ? AND vehicle_id = ?",
				Long.class, customer.getId(), firstVehicleId);
		Long conflictingBookingId = createDashboardBooking(customer, firstVehicleId, "WITH_DRIVER",
				pickup, returned, "conflict-" + suffix);
		Long concurrentDriverBookingId = createDashboardBooking(customer, secondVehicleId, "WITH_DRIVER",
				pickup, returned, "driver-conflict-" + suffix);
		Long rejectBookingId = createDashboardBooking(customer, firstVehicleId, "WITHOUT_DRIVER",
				pickup.plusDays(4), returned.plusDays(4), "reject-" + suffix);
		Long noDriverBookingId = createDashboardBooking(customer, secondVehicleId, "WITHOUT_DRIVER",
				pickup.plusDays(6), returned.plusDays(6), "without-driver-" + suffix);
		String token = jwtService.generateToken(fleetManager.getEmail());

		mockMvc.perform(get("/api/fleet-manager/bookings/requests")
						.param("status", "PENDING")
						.param("search", suffix)
						.header("Authorization", "Bearer " + token))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.length()").value(5))
				.andExpect(jsonPath("$[0].customer_name").value("Booking Customer " + suffix))
				.andExpect(jsonPath("$[0].customer_email").value("booking-customer-" + suffix + "@example.com"))
				.andExpect(jsonPath("$[0].customer_phone").value("9876500000"))
				.andExpect(jsonPath("$[0].vehicle_name").value(org.hamcrest.Matchers.startsWith("Booking Vehicle ")))
				.andExpect(jsonPath("$[0].brand").value("Booking Brand"))
				.andExpect(jsonPath("$[0].model").value("Model"))
				.andExpect(jsonPath("$[0].registration_number").value("BK-" + suffix + "-0"))
				.andExpect(jsonPath("$[0].vendor_name").value("Booking Vendor"))
				.andExpect(jsonPath("$[0].return_location").value("Test return"))
				.andExpect(jsonPath("$[0].amount").value(2200))
				.andExpect(jsonPath("$[0].payment_status").value("PENDING"))
				.andExpect(jsonPath("$[0].driver_assignment_status").value("NOT_ASSIGNED"));

		mockMvc.perform(post("/api/fleet-manager/bookings/" + confirmBookingId + "/review")
						.header("Authorization", "Bearer " + token)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsBytes(Map.of("decision", "CONFIRMED"))))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("CONFIRMED"));
		org.junit.jupiter.api.Assertions.assertEquals("CONFIRMED", jdbcTemplate.queryForObject(
				"SELECT status FROM bookings WHERE id = ?", String.class, confirmBookingId));

		mockMvc.perform(post("/api/fleet-manager/bookings/" + conflictingBookingId + "/review")
						.header("Authorization", "Bearer " + token)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsBytes(Map.of("decision", "CONFIRMED"))))
				.andExpect(status().isConflict());
		org.junit.jupiter.api.Assertions.assertEquals("PENDING", jdbcTemplate.queryForObject(
				"SELECT status FROM bookings WHERE id = ?", String.class, conflictingBookingId));

		mockMvc.perform(post("/api/fleet-manager/bookings/" + rejectBookingId + "/review")
						.header("Authorization", "Bearer " + token)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsBytes(Map.of("decision", "REJECTED"))))
				.andExpect(status().isBadRequest());
		String rejectionReason = "Vehicle is unavailable for those dates.";
		mockMvc.perform(post("/api/fleet-manager/bookings/" + rejectBookingId + "/review")
						.header("Authorization", "Bearer " + token)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsBytes(Map.of(
								"decision", "REJECTED", "reason", rejectionReason))))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("REJECTED"));
		org.junit.jupiter.api.Assertions.assertEquals(rejectionReason, jdbcTemplate.queryForObject(
				"SELECT vendor_rejection_reason FROM bookings WHERE id = ?", String.class, rejectBookingId));
		mockMvc.perform(get("/api/fleet-manager/bookings/requests")
						.param("status", "REJECTED")
						.param("search", suffix)
						.header("Authorization", "Bearer " + token))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.length()").value(1))
				.andExpect(jsonPath("$[0].id").value(rejectBookingId))
				.andExpect(jsonPath("$[0].rejection_reason").value(rejectionReason));

		String unauthorizedToken = jwtService.generateToken(unauthorizedManager.getEmail());
		mockMvc.perform(get("/api/driver/auth/vehicle-categories"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$", org.hamcrest.Matchers.hasItems("Cars", "Two-Wheelers", "Commercial Vehicles")));
		User outsideDriver = createDashboardUser(RoleName.DRIVER, "Outside Booking Driver",
				"outside-booking-driver-" + suffix + "@example.com", "APPROVED", true);
		addDashboardDriverApplication(outsideDriver, suffix + "-outside");
		jdbcTemplate.update("UPDATE driver_applications SET vehicle_categories = 'Two-Wheelers' WHERE user_id = ?",
				outsideDriver.getId());
		jdbcTemplate.update("INSERT INTO fleet_manager_driver_access (fleet_manager_id, driver_id) VALUES (?, ?)",
				unauthorizedManager.getId(), outsideDriver.getId());

		String driverPicker = "/api/fleet-manager/bookings/" + confirmBookingId + "/eligible-drivers";
		jdbcTemplate.update("UPDATE driver_applications SET vehicle_categories = ? WHERE user_id = ?",
				"Cars, Two-Wheelers", firstDriver.getId());
		jdbcTemplate.update("UPDATE driver_applications SET vehicle_categories = ? WHERE user_id = ?",
				"Cars, Commercial Vehicles", secondDriver.getId());
		for (var category : Map.of("Two-Wheelers", firstDriver, "Commercial Vehicles", secondDriver).entrySet()) {
			jdbcTemplate.update("UPDATE vehicles SET category = ? WHERE id = ?", category.getKey(), firstVehicleId);
			mockMvc.perform(get(driverPicker).header("Authorization", "Bearer " + token))
					.andExpect(status().isOk())
					.andExpect(jsonPath("$[*].id", org.hamcrest.Matchers.contains(category.getValue().getId().intValue())));
		}
		jdbcTemplate.update("UPDATE vehicles SET category = 'Cars' WHERE id = ?", firstVehicleId);
		mockMvc.perform(get(driverPicker).header("Authorization", "Bearer " + token))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$[*].id", org.hamcrest.Matchers.containsInAnyOrder(
						firstDriver.getId().intValue(), secondDriver.getId().intValue())));
		jdbcTemplate.update("UPDATE driver_applications SET license_expiry_date = ? WHERE user_id = ?",
				pickup.toLocalDate(), firstDriver.getId());
		mockMvc.perform(get(driverPicker).header("Authorization", "Bearer " + token))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$[*].id", org.hamcrest.Matchers.contains(secondDriver.getId().intValue())));
		jdbcTemplate.update("UPDATE driver_applications SET license_expiry_date = ? WHERE user_id = ?",
				returned.toLocalDate(), firstDriver.getId());
		mockMvc.perform(post("/api/fleet-manager/bookings/" + confirmBookingId + "/assign-driver")
						.header("Authorization", "Bearer " + token)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsBytes(Map.of("driverId", outsideDriver.getId()))))
				.andExpect(status().isConflict());

		mockMvc.perform(get("/api/fleet-manager/bookings/" + confirmBookingId + "/eligible-drivers")
						.header("Authorization", "Bearer " + unauthorizedToken))
				.andExpect(status().isForbidden());
		mockMvc.perform(post("/api/fleet-manager/bookings/" + confirmBookingId + "/assign-driver")
						.header("Authorization", "Bearer " + unauthorizedToken)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsBytes(Map.of("driverId", firstDriver.getId()))))
				.andExpect(status().isForbidden());
		mockMvc.perform(get("/api/fleet-manager/bookings/" + confirmBookingId + "/eligible-drivers")
						.header("Authorization", "Bearer " + token))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$[*].id",
						org.hamcrest.Matchers.hasItems(firstDriver.getId().intValue(), secondDriver.getId().intValue())));
		mockMvc.perform(post("/api/fleet-manager/bookings/" + confirmBookingId + "/assign-driver")
						.header("Authorization", "Bearer " + token)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsBytes(Map.of("driverId", firstDriver.getId()))))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.assignmentStatus").value("PENDING_DRIVER_RESPONSE"));
		String rosterPath = "/api/fleet-manager/drivers/catalog";
		mockMvc.perform(get(rosterPath).header("Authorization", "Bearer " + token))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.items[0].id").value(firstDriver.getId()))
				.andExpect(jsonPath("$.items[0].booking_id").value(confirmBookingId))
				.andExpect(jsonPath("$.items[0].availability").value("ASSIGNED"))
				.andExpect(jsonPath("$.items[0].assignment_status").value("REQUESTED"));
		mockMvc.perform(get("/api/fleet-manager/bookings/requests")
						.param("bookingId", confirmBookingId.toString())
						.header("Authorization", "Bearer " + token))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.length()").value(1))
				.andExpect(jsonPath("$[0].driver_id").value(firstDriver.getId()))
				.andExpect(jsonPath("$[0].driver_name").value(firstDriver.getFullName()))
				.andExpect(jsonPath("$[0].driver_email").value(firstDriver.getEmail()))
				.andExpect(jsonPath("$[0].license_number").value("DL-" + suffix + "-booking-a"));
		mockMvc.perform(get("/api/fleet-manager/drivers/" + firstDriver.getId() + "/assignments")
						.header("Authorization", "Bearer " + token))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$[0].booking_id").value(confirmBookingId));
		mockMvc.perform(get("/api/fleet-manager/drivers/" + firstDriver.getId() + "/assignments")
						.header("Authorization", "Bearer " + unauthorizedToken))
				.andExpect(status().isNotFound());

		Long firstAssignmentId = jdbcTemplate.queryForObject("""
				SELECT id FROM fleet_vehicle_assignments WHERE booking_id = ? AND driver_id = ?
				""", Long.class, confirmBookingId, firstDriver.getId());
		org.junit.jupiter.api.Assertions.assertEquals(1, jdbcTemplate.queryForObject("""
				SELECT COUNT(*) FROM fleet_vehicle_assignments
				WHERE booking_id = ? AND driver_id = ? AND status = 'REQUESTED'
				""", Integer.class, confirmBookingId, firstDriver.getId()));
		mockMvc.perform(get("/api/fleet-manager/bookings/requests")
						.param("status", "DRIVER_ASSIGNMENT_PENDING")
						.param("search", suffix)
						.header("Authorization", "Bearer " + token))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.length()").value(1))
				.andExpect(jsonPath("$[0].id").value(confirmBookingId))
				.andExpect(jsonPath("$[0].driver_assignment_status").value("PENDING_DRIVER_RESPONSE"))
				.andExpect(jsonPath("$[0].can_assign_driver").value(true));
		String firstDriverToken = jwtService.generateToken(firstDriver.getEmail());
		mockMvc.perform(get("/api/driver/bookings")
						.header("Authorization", "Bearer " + firstDriverToken))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.assignmentRequests.length()").value(1))
				.andExpect(jsonPath("$.assignmentRequests[0].booking_id").value(confirmBookingId))
				.andExpect(jsonPath("$.assignmentRequests[0].customer_name").value("Booking Customer " + suffix))
				.andExpect(jsonPath("$.assignmentRequests[0].customer_phone").value("9876500000"))
				.andExpect(jsonPath("$.assignmentRequests[0].customer_email")
						.value("booking-customer-" + suffix + "@example.com"))
				.andExpect(jsonPath("$.assignmentRequests[0].brand").value("Booking Brand"))
				.andExpect(jsonPath("$.assignmentRequests[0].model").value("Model"));
		String secondDriverToken = jwtService.generateToken(secondDriver.getEmail());
		mockMvc.perform(get("/api/driver/bookings").header("Authorization", "Bearer " + secondDriverToken))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.assignmentRequests.length()").value(0));
		mockMvc.perform(put("/api/driver/assignments/" + firstAssignmentId + "/response")
						.header("Authorization", "Bearer " + secondDriverToken)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsBytes(Map.of("decision", "ACCEPTED"))))
				.andExpect(status().isNotFound());
		mockMvc.perform(put("/api/driver/assignments/" + firstAssignmentId + "/response")
						.header("Authorization", "Bearer " + firstDriverToken)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsBytes(Map.of("decision", "REJECTED"))))
				.andExpect(status().isBadRequest());
		mockMvc.perform(put("/api/driver/assignments/" + firstAssignmentId + "/response")
						.header("Authorization", "Bearer " + firstDriverToken)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsBytes(Map.of("decision", "REJECTED", "reason", "Unavailable for pickup"))))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.assignmentStatus").value("REJECTED"));
		org.junit.jupiter.api.Assertions.assertEquals("REJECTED", jdbcTemplate.queryForObject("""
				SELECT status FROM fleet_vehicle_assignments WHERE id = ?
				""", String.class, firstAssignmentId));
		org.junit.jupiter.api.Assertions.assertEquals("Unavailable for pickup", jdbcTemplate.queryForObject(
				"SELECT rejection_reason FROM fleet_vehicle_assignments WHERE id = ?", String.class, firstAssignmentId));
		mockMvc.perform(get("/api/fleet-manager/bookings/requests")
						.param("status", "CONFIRMED")
						.param("search", suffix)
						.header("Authorization", "Bearer " + token))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$[0].id").value(confirmBookingId))
				.andExpect(jsonPath("$[0].driver_assignment_status").value("REJECTED"))
				.andExpect(jsonPath("$[0].driver_rejection_reason").value("Unavailable for pickup"));
		mockMvc.perform(get("/api/fleet-manager/bookings/" + confirmBookingId + "/eligible-drivers")
						.header("Authorization", "Bearer " + token))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$[*].id",
						org.hamcrest.Matchers.hasItems(firstDriver.getId().intValue(), secondDriver.getId().intValue())));
		mockMvc.perform(post("/api/fleet-manager/bookings/" + confirmBookingId + "/assign-driver")
						.header("Authorization", "Bearer " + token)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsBytes(Map.of("driverId", secondDriver.getId()))))
						.andExpect(status().isOk());
		Long retryAssignmentId = jdbcTemplate.queryForObject("""
				SELECT id FROM fleet_vehicle_assignments WHERE booking_id = ? AND driver_id = ?
				  AND status = 'REQUESTED'
				""", Long.class, confirmBookingId, secondDriver.getId());
		mockMvc.perform(get("/api/driver/bookings")
						.header("Authorization", "Bearer " + secondDriverToken))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.assignmentRequests.length()").value(1));
		mockMvc.perform(put("/api/driver/assignments/" + retryAssignmentId + "/response")
						.header("Authorization", "Bearer " + secondDriverToken)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsBytes(Map.of("decision", "ACCEPTED"))))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.assignmentStatus").value("ACCEPTED"));
		org.junit.jupiter.api.Assertions.assertEquals("ACCEPTED", jdbcTemplate.queryForObject("""
				SELECT status FROM fleet_vehicle_assignments WHERE id = ?
				""", String.class, retryAssignmentId));

		mockMvc.perform(post("/api/fleet-manager/bookings/" + concurrentDriverBookingId + "/review")
						.header("Authorization", "Bearer " + token)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsBytes(Map.of("decision", "CONFIRMED"))))
				.andExpect(status().isOk());
		mockMvc.perform(get("/api/fleet-manager/bookings/" + concurrentDriverBookingId + "/eligible-drivers")
						.header("Authorization", "Bearer " + token))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$[*].id", org.hamcrest.Matchers.hasItem(firstDriver.getId().intValue())));
		mockMvc.perform(post("/api/fleet-manager/bookings/" + concurrentDriverBookingId + "/assign-driver")
						.header("Authorization", "Bearer " + token)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsBytes(Map.of("driverId", firstDriver.getId()))))
						.andExpect(status().isOk());
		Long concurrentAssignmentId = jdbcTemplate.queryForObject("""
				SELECT id FROM fleet_vehicle_assignments WHERE booking_id = ? AND driver_id = ?
				""", Long.class, concurrentDriverBookingId, firstDriver.getId());
		mockMvc.perform(put("/api/driver/assignments/" + concurrentAssignmentId + "/response")
						.header("Authorization", "Bearer " + firstDriverToken)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsBytes(Map.of("decision", "ACCEPTED"))))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.assignmentStatus").value("ACCEPTED"));
		Long overlappingBookingId = createDashboardBooking(customer, dashboardVehicleId(vehicleTitles[2]),
				"WITH_DRIVER", pickup, returned, "overlap-probe-" + suffix);
		mockMvc.perform(post("/api/fleet-manager/bookings/" + overlappingBookingId + "/review")
						.header("Authorization", "Bearer " + token)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsBytes(Map.of("decision", "CONFIRMED"))))
				.andExpect(status().isOk());
		mockMvc.perform(get("/api/fleet-manager/bookings/" + overlappingBookingId + "/eligible-drivers")
						.header("Authorization", "Bearer " + token))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$[*].id", org.hamcrest.Matchers.everyItem(org.hamcrest.Matchers.not(org.hamcrest.Matchers.isOneOf(
						firstDriver.getId().intValue(), secondDriver.getId().intValue())))));
		mockMvc.perform(post("/api/fleet-manager/bookings/" + overlappingBookingId + "/assign-driver")
						.header("Authorization", "Bearer " + token)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsBytes(Map.of("driverId", firstDriver.getId()))))
				.andExpect(status().isConflict());

		mockMvc.perform(post("/api/fleet-manager/bookings/" + confirmBookingId + "/assign-driver")
						.header("Authorization", "Bearer " + token)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsBytes(Map.of("driverId", firstDriver.getId()))))
				.andExpect(status().isConflict());
		org.junit.jupiter.api.Assertions.assertEquals(1, jdbcTemplate.queryForObject("""
				SELECT COUNT(*) FROM fleet_vehicle_assignments
				WHERE booking_id = ? AND status IN ('REQUESTED','PENDING','ACCEPTED','ASSIGNED','IN_PROGRESS')
				""", Integer.class, confirmBookingId));

		mockMvc.perform(get("/api/fleet-manager/bookings/requests")
						.param("status", "DRIVER_ASSIGNED")
						.param("search", suffix)
						.header("Authorization", "Bearer " + token))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.length()").value(2))
				.andExpect(jsonPath("$[0].driver_assignment_status").value("ACCEPTED"))
				.andExpect(jsonPath("$[0].driver_name").isNotEmpty())
				.andExpect(jsonPath("$[0].driver_phone").value("9876500000"));

		mockMvc.perform(post("/api/fleet-manager/bookings/" + noDriverBookingId + "/review")
						.header("Authorization", "Bearer " + token)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsBytes(Map.of("decision", "CONFIRMED"))))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.message").value("Upload both Government ID and Driving Licence documents before booking without a driver"));
		jdbcTemplate.update("""
				INSERT INTO customer_kyc_documents
					(customer_id, document_category, document_type, status, document_storage_key)
				VALUES (?, 'GOVERNMENT_ID', 'NATIONAL_ID', 'UPLOADED', 'test-government-id')
				""", customer.getId());
		jdbcTemplate.update("""
				INSERT INTO customer_kyc_documents
					(customer_id, document_category, document_type, status, document_storage_key)
				VALUES (?, 'DRIVING_LICENSE', 'DRIVING_LICENSE', 'UPLOADED', 'test-driving-license')
				""", customer.getId());

		mockMvc.perform(post("/api/fleet-manager/bookings/" + noDriverBookingId + "/review")
						.header("Authorization", "Bearer " + token)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsBytes(Map.of("decision", "CONFIRMED"))))
				.andExpect(status().isOk());
		mockMvc.perform(get("/api/fleet-manager/bookings/requests")
						.param("status", "CONFIRMED")
						.param("search", suffix)
						.header("Authorization", "Bearer " + token))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.length()").value(4))
				.andExpect(jsonPath("$[3].driver_assignment_status").value("NOT_ASSIGNED"));
		mockMvc.perform(get("/api/driver/profile").header("Authorization", "Bearer " + secondDriverToken))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.email").value(secondDriver.getEmail()));
		mockMvc.perform(get(rosterPath + "/" + secondDriver.getId())
						.header("Authorization", "Bearer " + token))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.id").value(secondDriver.getId()))
				.andExpect(jsonPath("$.booking_id").value(confirmBookingId))
				.andExpect(jsonPath("$.assignment_status").value("ACCEPTED"));
		String trip = "/api/driver/bookings/" + confirmBookingId + "/trip";
		mockMvc.perform(put(trip + "/start").header("Authorization", "Bearer " + firstDriverToken))
				.andExpect(status().isForbidden());
		mockMvc.perform(put(trip + "/start").header("Authorization", "Bearer " + secondDriverToken))
				.andExpect(status().isConflict());
		jdbcTemplate.update("UPDATE bookings SET status = 'ACTIVE' WHERE id = ?", confirmBookingId);
		mockMvc.perform(put(trip + "/finish").header("Authorization", "Bearer " + secondDriverToken))
				.andExpect(status().isConflict());
		mockMvc.perform(put(trip + "/start").header("Authorization", "Bearer " + secondDriverToken))
				.andExpect(status().isNoContent());
		mockMvc.perform(put(trip + "/finish").header("Authorization", "Bearer " + secondDriverToken))
				.andExpect(status().isNoContent());
		mockMvc.perform(get("/api/driver/bookings").header("Authorization", "Bearer " + secondDriverToken))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.bookings[0].trip_finished_at").isNotEmpty())
				.andExpect(jsonPath("$.bookings[0].customer_email").isNotEmpty());
		mockMvc.perform(get("/api/fleet-manager/bookings/" + noDriverBookingId + "/eligible-drivers")
						.header("Authorization", "Bearer " + token))
				.andExpect(status().isConflict());
		mockMvc.perform(post("/api/fleet-manager/bookings/" + noDriverBookingId + "/assign-driver")
						.header("Authorization", "Bearer " + token)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsBytes(Map.of("driverId", firstDriver.getId()))))
				.andExpect(status().isConflict());
		org.junit.jupiter.api.Assertions.assertEquals(0, jdbcTemplate.queryForObject("""
				SELECT COUNT(*) FROM fleet_vehicle_assignments WHERE booking_id = ?
				""", Integer.class, noDriverBookingId));

		mockMvc.perform(post("/api/fleet-manager/bookings/" + conflictingBookingId + "/review")
						.header("Authorization", "Bearer " + unauthorizedToken)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsBytes(Map.of(
								"decision", "REJECTED", "reason", "Reviewed by another authorized Fleet Manager"))))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("REJECTED"));
		mockMvc.perform(get("/api/fleet-manager/bookings/requests")
						.param("search", suffix)
						.header("Authorization", "Bearer " + unauthorizedToken))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.length()").value(0));

		User inactiveManager = createDashboardUser(RoleName.FLEET_MANAGER, "Inactive Manager",
				"inactive-booking-manager-" + suffix + "@example.com", "ACTIVE", false);
		String inactiveManagerToken = jwtService.generateToken(inactiveManager.getEmail());
		mockMvc.perform(get("/api/fleet-manager/bookings/requests")
						.header("Authorization", "Bearer " + inactiveManagerToken))
				.andExpect(status().isForbidden());
		String customerToken = jwtService.generateToken(customer.getEmail());
		mockMvc.perform(get("/api/fleet-manager/bookings/requests")
						.header("Authorization", "Bearer " + customerToken))
				.andExpect(status().isForbidden());
	}

	@Test
	void approvedVendorCanCreateVehicleAndUploadPhotos() throws Exception {
		String email = "vehicle-vendor-" + UUID.randomUUID() + "@example.com";
		Role vendorRole = roleRepository.findByName(RoleName.VENDOR).orElseThrow();
		User vendor = new User();
		vendor.setFirstName("Vehicle");
		vendor.setLastName("Vendor");
		vendor.setFullName("Vehicle Vendor");
		vendor.setEmail(email);
		vendor.setPassword("not-used-by-this-request");
		vendor.setRole(RoleName.VENDOR);
		vendor.setRoles(Set.of(vendorRole));
		vendor.setApprovalStatus("APPROVED");
		vendor.setActive(true);
		userRepository.saveAndFlush(vendor);
		String token = jwtService.generateToken(email);
		String suffix = UUID.randomUUID().toString();

		Map<String, Object> vehicle = Map.ofEntries(
				Map.entry("category", "Car"),
				Map.entry("title", "Test vehicle"),
				Map.entry("brand", "Example"),
				Map.entry("model", "Model"),
				Map.entry("year", 2024),
				Map.entry("registrationNumber", "KA01AB" + suffix.substring(0, 4)),
				Map.entry("color", "Blue"),
				Map.entry("seatingCapacity", 5),
				Map.entry("mileage", 16.5),
				Map.entry("features", "Air conditioning, GPS"),
				Map.entry("dailyRate", 1800),
				Map.entry("hourlyRate", 250),
				Map.entry("securityDeposit", 5000),
				Map.entry("kmLimitPerDay", 150),
				Map.entry("extraKmCharge", 12),
				Map.entry("withDriverRate", 800),
				Map.entry("city", "Bengaluru"),
				Map.entry("location", "Central Bengaluru"));
		String created = mockMvc.perform(post("/api/vendor/vehicles")
						.header("Authorization", "Bearer " + token)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsBytes(vehicle)))
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.registration_number").value("KA01AB" + suffix.substring(0, 4)))
				.andExpect(jsonPath("$.security_deposit").value(5000))
				.andReturn().getResponse().getContentAsString();
		long vehicleId = objectMapper.readTree(created).get("id").asLong();

		when(cloudinaryImageStorage.store(any(), anyString(), anyBoolean())).thenReturn(
				new CloudinaryImageStorage.StoredAsset(
						"smartride/vehicles/photos/test-photo", "https://res.cloudinary.com/test/image/upload/test-photo",
						"vehicle.jpg", "image/jpeg", "image"));
		mockMvc.perform(multipart("/api/vendor/vehicles/" + vehicleId + "/media")
						.file(new MockMultipartFile("photos", "vehicle.jpg", "image/jpeg",
								new byte[] {(byte) 0xff, (byte) 0xd8, (byte) 0xff}))
						.header("Authorization", "Bearer " + token))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$[0].media_type").value("PHOTO"))
				.andExpect(jsonPath("$[0].original_name").value("vehicle.jpg"));

		mockMvc.perform(get("/api/vendor/vehicles/" + vehicleId + "/media")
						.header("Authorization", "Bearer " + token))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.length()").value(1));
	}

	@Test
	void adminDashboardLoadsTotalsAndRevenueForEachPeriod() throws Exception {
		User admin = createDashboardUser(RoleName.ADMIN, "Dashboard Admin",
				"dashboard-" + UUID.randomUUID() + "@example.com", "APPROVED", true);
		String authorization = "Bearer " + jwtService.generateToken(admin.getEmail());
		for (String period : Set.of("day", "week", "month", "year")) {
			mockMvc.perform(get("/api/admin/dashboard").param("period", period).header("Authorization", authorization))
					.andExpect(status().isOk())
					.andExpect(jsonPath("$.statistics.payments").isNumber())
					.andExpect(jsonPath("$.statistics.uploaded_kyc").isNumber())
					.andExpect(jsonPath("$.revenue").isArray())
					.andExpect(jsonPath("$.activities").isArray())
					.andExpect(jsonPath("$.unreadNotifications").isNumber());
		}
	}

	@Test
	void adminCanBrowseVehiclesForEachVendorWithCountsFiltersAndMedia() throws Exception {
		String suffix = UUID.randomUUID().toString().substring(0, 8);
		User admin = createDashboardUser(RoleName.ADMIN, "Vendor Vehicles Admin", "admin-" + suffix + "@example.com", "APPROVED", true);
		User first = createDashboardUser(RoleName.VENDOR, "First " + suffix, "first-" + suffix + "@example.com", "APPROVED", true);
		User second = createDashboardUser(RoleName.VENDOR, "Second " + suffix, "second-" + suffix + "@example.com", "APPROVED", true);
		User empty = createDashboardUser(RoleName.VENDOR, "Empty " + suffix, "empty-" + suffix + "@example.com", "APPROVED", true);
		String auth = "Bearer " + jwtService.generateToken(admin.getEmail());
		String vendorAuth = "Bearer " + jwtService.generateToken(first.getEmail());
		String firstPath = vendorVehiclesPath(first, suffix + "-A");
		String secondPath = vendorVehiclesPath(second, suffix + "-B");
		String emptyPath = vendorVehiclesPath(empty, suffix + "-C");
		long sedanId = addVendorVehicle(first, "Amber Sedan " + suffix, "Cars", "MH-AMBER-" + suffix, "APPROVED");
		addVendorVehicle(first, "Amber Scooter " + suffix, "Two-Wheelers", "MH-SCOOT-" + suffix, null);
		addVendorVehicle(first, "Amber Van " + suffix, "Cars", "MH-VAN-" + suffix, "REJECTED");
		long otherId = addVendorVehicle(second, "Amber Second " + suffix, "Cars", "MH-SECOND-" + suffix, "APPROVED");
		addVendorVehicle(second, "Second Scooter " + suffix, "Two-Wheelers", "MH-OTHER-" + suffix, "PENDING");

		byte[] jpg = {(byte) 0xff, (byte) 0xd8, (byte) 0xff};
		byte[] pdf = "%PDF-1.4\nregistration".getBytes(StandardCharsets.UTF_8);
		for (var file : Map.of("cover-" + suffix + ".jpg", jpg, "certificate-" + suffix + ".pdf", pdf).entrySet()) {
			String key = file.getKey();
			Files.write(tempDir.resolve(key), file.getValue());
			boolean photo = key.endsWith(".jpg");
			jdbcTemplate.update("""
					INSERT INTO vehicle_media (vehicle_id, media_type, storage_key, original_name, content_type)
					VALUES (?, ?, ?, ?, ?)
					""", sedanId, photo ? "PHOTO" : "REGISTRATION", key, key, photo ? "image/jpeg" : "application/pdf");
		}
		when(vendorDocumentStorage.resolve(anyString())).thenAnswer(invocation -> tempDir.resolve(invocation.<String>getArgument(0)));

		for (var expected : Map.of(first, 3, second, 2, empty, 0).entrySet()) {
			mockMvc.perform(get("/api/admin/vendors").param("search", expected.getKey().getEmail()).header("Authorization", auth))
					.andExpect(status().isOk()).andExpect(jsonPath("$.items[0].totalVehicles").value(expected.getValue()));
		}
		mockMvc.perform(get(firstPath).header("Authorization", auth))
				.andExpect(status().isOk()).andExpect(jsonPath("$.vendor.id").value(first.getId()))
				.andExpect(jsonPath("$.statistics.total").value(3))
				.andExpect(jsonPath("$.statistics.approved").value(1))
				.andExpect(jsonPath("$.statistics.pending").value(1))
				.andExpect(jsonPath("$.statistics.rejected").value(1))
				.andExpect(jsonPath("$.categories.length()").value(2))
				.andExpect(jsonPath("$.items.length()").value(3))
				.andExpect(jsonPath("$.items[?(@.id == " + otherId + ")]").isEmpty());
		mockMvc.perform(get(secondPath).param("search", "amber").header("Authorization", auth))
				.andExpect(status().isOk()).andExpect(jsonPath("$.statistics.total").value(2))
				.andExpect(jsonPath("$.totalElements").value(1)).andExpect(jsonPath("$.items[0].id").value(otherId));
		mockMvc.perform(get(firstPath).param("status", "pending").param("category", "Two-Wheelers").header("Authorization", auth))
				.andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(1))
				.andExpect(jsonPath("$.items[0].title").value("Amber Scooter " + suffix));
		mockMvc.perform(get(firstPath).param("category", "Cars").param("size", "1").param("page", "1").header("Authorization", auth))
				.andExpect(status().isOk()).andExpect(jsonPath("$.totalPages").value(2))
				.andExpect(jsonPath("$.items[0].id").value(sedanId));
		mockMvc.perform(get(emptyPath).header("Authorization", auth))
				.andExpect(status().isOk()).andExpect(jsonPath("$.statistics.total").value(0))
				.andExpect(jsonPath("$.items").isEmpty());

		String listing = mockMvc.perform(get(firstPath).param("search", "mh-amber").header("Authorization", auth))
				.andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(1))
				.andExpect(jsonPath("$.items[0].document_count").value(1)).andReturn().getResponse().getContentAsString();
		long coverId = objectMapper.readTree(listing).at("/items/0/cover_id").asLong();
		String mediaPath = "/api/admin/vehicles/" + sedanId + "/media";
		mockMvc.perform(get(mediaPath + "/" + coverId).header("Authorization", auth))
				.andExpect(status().isOk()).andExpect(content().contentType("image/jpeg")).andExpect(content().bytes(jpg));
		String media = mockMvc.perform(get(mediaPath).header("Authorization", auth))
				.andExpect(status().isOk()).andExpect(jsonPath("$[1].media_type").value("REGISTRATION"))
				.andReturn().getResponse().getContentAsString();
		long documentId = objectMapper.readTree(media).get(1).get("id").asLong();
		mockMvc.perform(get(mediaPath + "/" + documentId).header("Authorization", auth))
				.andExpect(status().isOk()).andExpect(content().contentType("application/pdf")).andExpect(content().bytes(pdf));
		mockMvc.perform(get(secondPath).header("Authorization", vendorAuth)).andExpect(status().isForbidden());
		mockMvc.perform(get("/api/vendor/vehicles/" + sedanId).header("Authorization", vendorAuth)).andExpect(status().isOk());
		mockMvc.perform(get("/api/vendor/vehicles/" + otherId + "/media").header("Authorization", vendorAuth))
				.andExpect(status().isNotFound());
	}

	private String vendorVehiclesPath(User vendor, String applicationNumber) {
		jdbcTemplate.update("""
				INSERT INTO vendor_applications (user_id, application_number, business_name, business_type,
				    business_email, business_mobile, business_address, city, state, pincode, status, submitted_at)
				VALUES (?, ?, 'Test Rentals', 'Individual', ?, '9876543210',
				    '1 Test Street', 'Pune', 'Maharashtra', '411001', 'APPROVED', CURRENT_TIMESTAMP)
				""", vendor.getId(), applicationNumber, vendor.getEmail());
		long id = jdbcTemplate.queryForObject("SELECT id FROM vendor_applications WHERE user_id = ?", Long.class, vendor.getId());
		return "/api/admin/vendors/" + id + "/vehicles";
	}

	private long addVendorVehicle(User vendor, String title, String category, String registration, String status) {
		jdbcTemplate.update("""
				INSERT INTO vehicles (vendor_id, title, category, registration_number, daily_rate, approval_status)
				VALUES (?, ?, ?, ?, 1500, ?)
				""", vendor.getId(), title, category, registration, status);
		return dashboardVehicleId(title);
	}

	@Test
	void adminCanCreateEditAndReviewVehicleFiles() throws Exception {
		String suffix = UUID.randomUUID().toString();
		User vendor = createDashboardUser(RoleName.VENDOR, "Admin Fleet Vendor", "fleet-" + suffix + "@example.com", "APPROVED", true);
		User admin = createDashboardUser(RoleName.ADMIN, "Fleet Admin", "admin-" + suffix + "@example.com", "APPROVED", true);
		String adminAuth = "Bearer " + jwtService.generateToken(admin.getEmail());
		String vendorAuth = "Bearer " + jwtService.generateToken(vendor.getEmail());
		String title = "Admin vehicle " + suffix;
		Map<String, Object> vehicle = new java.util.HashMap<>(Map.of(
				"title", title, "category", "Cars", "brand", "Example", "model", "Sedan",
				"year", 2024, "seatingCapacity", 5, "dailyRate", 1800, "city", "Pune", "location", "Baner"));
		String created = mockMvc.perform(post("/api/admin/vehicles").param("vendorId", vendor.getId().toString())
						.header("Authorization", adminAuth).contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsBytes(vehicle)))
				.andExpect(status().isCreated()).andExpect(jsonPath("$.approval_status").value("PENDING"))
				.andReturn().getResponse().getContentAsString();
		String path = "/api/admin/vehicles/" + objectMapper.readTree(created).get("id").asLong();

		byte[] jpg = {(byte) 0xff, (byte) 0xd8, (byte) 0xff};
		byte[] pdf = "%PDF-1.4\nregistration".getBytes(StandardCharsets.UTF_8);
		Files.write(tempDir.resolve("test-cover.jpg"), jpg);
		Files.write(tempDir.resolve("test-registration.pdf"), pdf);
		when(vendorDocumentStorage.store(any(), anyBoolean())).thenAnswer(invocation -> {
			boolean photo = invocation.getArgument(1);
			return photo ? new VendorDocumentStorage.StoredFile("test-cover.jpg", ".jpg", "image/jpeg")
					: new VendorDocumentStorage.StoredFile("test-registration.pdf", ".pdf", "application/pdf");
		});
		when(vendorDocumentStorage.resolve(anyString())).thenAnswer(invocation -> tempDir.resolve(invocation.<String>getArgument(0)));
		mockMvc.perform(multipart(path + "/media")
						.file(new MockMultipartFile("photos", "cover.jpg", "image/jpeg", jpg))
						.file(new MockMultipartFile("registrationDocuments", "registration.pdf", "application/pdf", pdf))
						.header("Authorization", adminAuth))
				.andExpect(status().isNoContent());
		String media = mockMvc.perform(get(path + "/media").header("Authorization", adminAuth))
				.andExpect(status().isOk()).andExpect(jsonPath("$[1].media_type").value("REGISTRATION"))
				.andReturn().getResponse().getContentAsString();
		long documentId = objectMapper.readTree(media).get(1).get("id").asLong();
		mockMvc.perform(get(path + "/media/" + documentId).header("Authorization", vendorAuth))
				.andExpect(status().isForbidden());
		mockMvc.perform(get(path + "/media/" + documentId).header("Authorization", adminAuth))
				.andExpect(status().isOk()).andExpect(content().bytes(pdf));
		mockMvc.perform(get("/api/admin/vehicles").param("search", title).header("Authorization", adminAuth))
				.andExpect(status().isOk()).andExpect(jsonPath("$[0].document_count").value(1))
				.andExpect(jsonPath("$[0].cover_id").isNumber());
		vehicle.put("dailyRate", 1900);
		mockMvc.perform(put(path).header("Authorization", adminAuth).contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsBytes(vehicle)))
				.andExpect(status().isOk()).andExpect(jsonPath("$.daily_rate").value(1900))
				.andExpect(jsonPath("$.approval_status").value("PENDING"));
		mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete(path + "/media/" + documentId)
						.header("Authorization", adminAuth)).andExpect(status().isNoContent());
		mockMvc.perform(get(path + "/media/" + documentId).header("Authorization", adminAuth))
				.andExpect(status().isNotFound());
	}

	private User createDashboardUser(RoleName roleName, String name, String email,
									 String approvalStatus, boolean active) {
		Role role = roleRepository.findByName(roleName).orElseThrow();
		String[] nameParts = name.split(" ", 2);
		User user = new User();
		user.setFirstName(nameParts[0]);
		user.setLastName(nameParts.length > 1 ? nameParts[1] : "");
		user.setFullName(name);
		user.setEmail(email);
		user.setPhone("9876500000");
		user.setPassword("not-used-by-this-request");
		user.setRole(roleName);
		user.setRoles(Set.of(role));
		user.setApprovalStatus(approvalStatus);
		user.setActive(active);
		return userRepository.saveAndFlush(user);
	}

	private void addDashboardDriverApplication(User driver, String suffix) {
		jdbcTemplate.update("""
				INSERT INTO driver_applications (
					user_id, application_number, date_of_birth, address, city, state, pincode,
					license_number, license_expiry_date, experience_years, vehicle_categories,
					license_storage_key, license_original_name, license_content_type,
					identity_storage_key, identity_original_name, identity_content_type,
					terms_accepted, driver_policies_accepted
				) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, TRUE, TRUE)
				""", driver.getId(), "DASH-" + suffix, java.time.LocalDate.of(1990, 1, 1),
				"Dashboard driver address", "Bengaluru", "Karnataka", "560001",
				"DL-" + suffix, java.time.LocalDate.now().plusYears(5), 8, "Cars",
				"license-" + suffix, "license.pdf", "application/pdf",
				"identity-" + suffix, "identity.pdf", "application/pdf");
	}

	private Long createDashboardBooking(User customer, Long vehicleId, String bookingType,
										 java.time.LocalDateTime pickup, java.time.LocalDateTime returned,
										 String location) {
		jdbcTemplate.update("""
				INSERT INTO bookings (customer_id, vehicle_id, booking_type, pickup_date, return_date,
				                      pickup_location, return_location, status, amount, payment_status)
				VALUES (?, ?, ?, ?, ?, ?, 'Dashboard return', 'PENDING', 1200, 'PENDING')
				""", customer.getId(), vehicleId, bookingType, pickup, returned, location);
		return jdbcTemplate.queryForObject("""
				SELECT id FROM bookings WHERE customer_id = ? AND pickup_location = ?
				ORDER BY id DESC LIMIT 1
				""", Long.class, customer.getId(), location);
	}

	private Long dashboardVehicleId(String title) {
		return jdbcTemplate.queryForObject("SELECT id FROM vehicles WHERE title = ?", Long.class, title);
	}

	private com.fasterxml.jackson.databind.JsonNode findDashboardRow(
			com.fasterxml.jackson.databind.JsonNode rows, String key, long id) {
		for (com.fasterxml.jackson.databind.JsonNode row : rows) {
			if (row.path(key).asLong() == id) {
				return row;
			}
		}
		return null;
	}

}
