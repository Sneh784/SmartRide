package com.smartride.backend.service;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

final class BookingKyc {
    private BookingKyc() {}

    static void requireDocumentsUploaded(JdbcTemplate jdbc, Object bookingType, Object customerId) {
        if (!"WITHOUT_DRIVER".equalsIgnoreCase(String.valueOf(bookingType))) {
            return;
        }
        int uploadedCount = jdbc.queryForObject("""
                SELECT COUNT(DISTINCT document_category) FROM customer_kyc_documents
                WHERE customer_id = ?
                  AND document_category IN ('GOVERNMENT_ID', 'DRIVING_LICENSE')
                  AND UPPER(status) = 'UPLOADED'
                  AND document_storage_key IS NOT NULL
                """, Integer.class, customerId);
        if (uploadedCount < 2) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Upload both Government ID and Driving Licence documents before booking without a driver");
        }
    }
}
