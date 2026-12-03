package com.ims.shared;

import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class PaginationUtilsTest {

    private static final Sort DEFAULT_SORT = Sort.by(Sort.Direction.DESC, "createdAt");

    @Test
    void clampsNegativePageAndOversizedPageSize() {
        Pageable p = PaginationUtils.pageable(-5, 9999, DEFAULT_SORT);
        assertThat(p.getPageNumber()).isZero();
        assertThat(p.getPageSize()).isEqualTo(PaginationUtils.DEFAULT_MAX_PAGE_SIZE);
        assertThat(p.getSort()).isEqualTo(DEFAULT_SORT);

        Pageable small = PaginationUtils.pageable(2, 0, 50, DEFAULT_SORT);
        assertThat(small.getPageNumber()).isEqualTo(2);
        assertThat(small.getPageSize()).isEqualTo(1);
    }

    @Test
    void resolvesWhitelistedSortAndRejectsUnknownFields() {
        Map<String, String> allowed = Map.of("ref", "reference", "total", "totalAmount");

        Pageable asc = PaginationUtils.pageable(0, 25, 100, "ref,asc", allowed, DEFAULT_SORT);
        assertThat(asc.getSort()).isEqualTo(Sort.by(Sort.Direction.ASC, "reference"));

        Pageable desc = PaginationUtils.pageable(0, 25, 100, "total,desc", allowed, DEFAULT_SORT);
        assertThat(desc.getSort()).isEqualTo(Sort.by(Sort.Direction.DESC, "totalAmount"));

        Pageable fallback = PaginationUtils.pageable(0, 25, 100, "unknown,desc", allowed, DEFAULT_SORT);
        assertThat(fallback.getSort()).isEqualTo(DEFAULT_SORT);

        Pageable blank = PaginationUtils.pageable(0, 25, 100, "   ", allowed, DEFAULT_SORT);
        assertThat(blank.getSort()).isEqualTo(DEFAULT_SORT);
    }
}
