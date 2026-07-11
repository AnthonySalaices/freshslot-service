package dev.freshslot.service.api.v2;

import dev.freshslot.service.api.v2.dto.V2Dtos.StoreView;
import dev.freshslot.service.api.v2.dto.V2Dtos.StoresResponse;
import dev.freshslot.service.domain.DomainException;
import dev.freshslot.service.domain.ZipZones;
import dev.freshslot.service.domain.store.StoreCatalogV2;
import dev.freshslot.service.domain.store.V2ServiceType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The store-catalog read surface (PRD 6 R-6g): list, get, and R-6c resolution. */
@RestController
public class StoresControllerV2 {

    private final StoreCatalogV2 catalog;

    public StoresControllerV2(StoreCatalogV2 catalog) {
        this.catalog = catalog;
    }

    @GetMapping("/v2/stores")
    public StoresResponse list() {
        return StoresResponse.from(catalog.all());
    }

    @GetMapping("/v2/stores/{id}")
    public StoreView get(@PathVariable("id") String id) {
        return StoreView.from(catalog.byId(id)
                .orElseThrow(() -> DomainException.storeNotFound(id)));
    }

    @GetMapping("/v2/stores/resolve")
    public StoreView resolve(
            @RequestParam(name = "zip", required = false) String zip,
            @RequestParam(name = "serviceType", required = false) String serviceType) {
        if (!ZipZones.isValidZip(zip)) {
            throw DomainException.validation("Query parameter 'zip' must be a 5-digit ZIP code");
        }
        // The six-name v2 catalog only — the literal DRONE stays a 400 here too.
        V2ServiceType type = V2ServiceType.parse(serviceType)
                .orElseThrow(() -> DomainException.validation(
                        "Query parameter 'serviceType' must be one of DELIVERY, PICKUP, DRONE_DELIVERY, "
                                + "RX_DELIVERY, ON_DEMAND, AUTO_CARE"));
        return StoreView.from(catalog.resolve(zip, type)
                .orElseThrow(() -> DomainException.outOfArea(zip, type.name())));
    }
}
