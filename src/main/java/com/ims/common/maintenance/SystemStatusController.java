package com.ims.common.maintenance;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/system")
public class SystemStatusController {

    private final MaintenanceState state;

    public SystemStatusController(MaintenanceState state) {
        this.state = state;
    }

    @GetMapping("/status")
    @AllowedDuringMaintenance(reason = "Tells clients when maintenance starts and ends")
    public ResponseEntity<MaintenanceState.PublicStatus> status() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(state.publicStatus());
    }
}
