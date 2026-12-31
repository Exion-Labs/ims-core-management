package com.ims.accounting.api;

import com.ims.accounting.application.FinanceSetupService;
import com.ims.accounting.application.ReconciliationService;
import com.ims.entitlement.spi.Feature;
import com.ims.entitlement.spi.RequiresFeature;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Starting the books, closing periods, and checking the ledger. */
@RestController
@RequestMapping("/api/v1/finance")
@RequiresFeature(Feature.ACCOUNTING)
public class FinanceSetupController {

    private final FinanceSetupService setup;
    private final ReconciliationService reconciliation;

    public FinanceSetupController(FinanceSetupService setup, ReconciliationService reconciliation) {
        this.setup = setup;
        this.reconciliation = reconciliation;
    }

    @GetMapping("/setup")
    @PreAuthorize("hasAuthority('FINANCE:VIEW')")
    public FinanceSetupService.SetupView getSetup() {
        return setup.get();
    }

    @PostMapping("/setup")
    @PreAuthorize("hasAuthority('FINANCE:ADMIN')")
    public FinanceSetupService.SetupView beginSetup() {
        return setup.begin();
    }

    @PutMapping("/setup")
    @PreAuthorize("hasAuthority('FINANCE:ADMIN')")
    public FinanceSetupService.SetupView updateSetup(@Valid @RequestBody FinanceSetupService.UpdateSetupCommand cmd) {
        return setup.update(cmd);
    }

    @GetMapping("/setup/preview")
    @PreAuthorize("hasAuthority('FINANCE:ADMIN')")
    public FinanceSetupService.OpeningPreview previewOpening() {
        return setup.preview();
    }

    @PostMapping("/setup/activate")
    @PreAuthorize("hasAuthority('FINANCE:ADMIN')")
    public FinanceSetupService.SetupView startBooks(@Valid @RequestBody FinanceSetupService.StartBooksCommand cmd) {
        return setup.start(cmd);
    }

    @PutMapping("/financial-year")
    @PreAuthorize("hasAuthority('FINANCE:ADMIN')")
    public FinanceSetupService.SetupView setFinancialYear(@Valid @RequestBody FinanceSetupService.FinancialYearCommand cmd) {
        return setup.setFinancialYear(cmd);
    }

    @PutMapping("/closed-through")
    @PreAuthorize("hasAuthority('FINANCE:ADMIN')")
    public FinanceSetupService.SetupView closeBooks(@Valid @RequestBody FinanceSetupService.CloseBooksCommand cmd) {
        return setup.close(cmd);
    }

    @GetMapping("/reconciliation")
    @PreAuthorize("hasAuthority('FINANCE:VIEW')")
    public ReconciliationService.ReconciliationView checkLedger() {
        return reconciliation.check();
    }
}
