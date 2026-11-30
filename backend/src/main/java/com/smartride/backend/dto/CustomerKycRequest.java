package com.smartride.backend.dto;

import java.util.Locale;
import java.util.Set;

public record CustomerKycRequest(String documentCategory,
                                 String documentType,
                                 String documentNumber) {
    private static final Set<String> ID_TYPES = Set.of("PASSPORT", "NATIONAL_ID");

    public String normalizedCategory() {
        String category = documentCategory == null ? "" : documentCategory.trim().toUpperCase(Locale.ROOT);
        if (!category.isBlank()) return category;
        String type = documentType == null ? "" : documentType.trim().toUpperCase(Locale.ROOT);
        return "DRIVING_LICENSE".equals(type) ? type : ID_TYPES.contains(type) ? "GOVERNMENT_ID" : "";
    }

    public String normalizedType() {
        String type = documentType == null ? "" : documentType.trim().toUpperCase(Locale.ROOT);
        if (!type.isBlank()) return type;
        return switch (normalizedCategory()) {
            case "GOVERNMENT_ID" -> "NATIONAL_ID";
            case "DRIVING_LICENSE" -> "DRIVING_LICENSE";
            default -> "";
        };
    }

    public boolean hasSupportedType() {
        return switch (normalizedCategory()) {
            case "GOVERNMENT_ID" -> ID_TYPES.contains(normalizedType());
            case "DRIVING_LICENSE" -> "DRIVING_LICENSE".equals(normalizedType());
            default -> false;
        };
    }
}
