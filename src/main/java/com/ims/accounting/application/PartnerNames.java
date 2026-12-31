package com.ims.accounting.application;

import com.ims.partner.spi.PartnerReadPort;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Stream;

/** Looks up the names of customers and suppliers. The result accepts null and unknown identifiers. */
@Component
class PartnerNames {

    private final PartnerReadPort partners;

    PartnerNames(PartnerReadPort partners) {
        this.partners = partners;
    }

    Map<UUID, String> of(Stream<UUID> ids) {
        Map<UUID, String> names = new HashMap<>();
        partners.getCompanySummaries(ids.filter(Objects::nonNull).distinct().toList()).forEach((id, c) -> names.put(id, c.name()));
        return names;
    }
}
