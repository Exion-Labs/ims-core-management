package com.ims.shared;

import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

import java.util.Map;

/**
 * Shared pagination and whitelisted sort parser/clamp helper.
 */
public final class PaginationUtils {

    public static final int DEFAULT_MAX_PAGE_SIZE = 200;

    private PaginationUtils() {}

    public static Pageable pageable(int page, int size, Sort defaultSort) {
        return pageable(page, size, DEFAULT_MAX_PAGE_SIZE, null, Map.of(), defaultSort);
    }

    public static Pageable pageable(int page, int size, int maxSize, Sort defaultSort) {
        return pageable(page, size, maxSize, null, Map.of(), defaultSort);
    }

    public static Pageable pageable(
            int page,
            int size,
            int maxSize,
            String sortParam,
            Map<String, String> allowedSortFields,
            Sort defaultSort
    ) {
        int safePage = Math.max(0, page);
        int safeMax = Math.max(1, maxSize);
        int safeSize = Math.clamp(size, 1, safeMax);
        Sort resolvedSort = resolveSort(sortParam, allowedSortFields, defaultSort);
        return PageRequest.of(safePage, safeSize, resolvedSort);
    }

    public static Sort resolveSort(
            String sortParam,
            Map<String, String> allowedSortFields,
            Sort defaultSort
    ) {
        if (sortParam == null || sortParam.isBlank() || allowedSortFields == null || allowedSortFields.isEmpty()) {
            return defaultSort;
        }
        String[] parts = sortParam.trim().split(",", 2);
        String fieldKey = parts[0].trim();
        String entityField = allowedSortFields.get(fieldKey);
        if (entityField == null) {
            return defaultSort;
        }
        Sort.Direction direction = Sort.Direction.ASC;
        if (parts.length == 2 && "desc".equalsIgnoreCase(parts[1].trim())) {
            direction = Sort.Direction.DESC;
        }
        return Sort.by(direction, entityField);
    }
}
