package com.payshield;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

class ApiPageTest {
    @Test
    void createsSortedPageForSupportedFields() {
        var pageable = ApiPage.pageable(2, 25, "amount", "ASC");

        assertEquals(2, pageable.getPageNumber());
        assertEquals(25, pageable.getPageSize());
        assertEquals("amount", pageable.getSort().getOrderFor("amount").getProperty());
        assertEquals("ASC", pageable.getSort().getOrderFor("amount").getDirection().name());
    }

    @Test
    void rejectsUnsupportedSortsAndUnboundedPageSizes() {
        ResponseStatusException sortError =
                assertThrows(ResponseStatusException.class, () -> ApiPage.pageable(0, 20, "email", "DESC"));
        ResponseStatusException sizeError =
                assertThrows(ResponseStatusException.class, () -> ApiPage.pageable(0, 101, "createdAt", "DESC"));

        assertEquals(400, sortError.getStatusCode().value());
        assertEquals(400, sizeError.getStatusCode().value());
    }
}
