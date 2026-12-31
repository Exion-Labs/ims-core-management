package com.ims.accounting.api;

import com.ims.accounting.application.FinanceReportService;
import com.ims.accounting.application.FinanceReportService.Period;
import com.ims.accounting.application.SeasonService;
import com.ims.entitlement.spi.Feature;
import com.ims.entitlement.spi.RequiresFeature;
import com.ims.shared.exception.ValidationException;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/finance")
@RequiresFeature(Feature.ACCOUNTING)
public class FinanceReportController {

    private final FinanceReportService reports;
    private final SeasonService seasons;

    public FinanceReportController(FinanceReportService reports, SeasonService seasons) {
        this.reports = reports;
        this.seasons = seasons;
    }

    /** @param periods one or more date ranges, each written as 2026-04-01/2026-04-30 */
    @GetMapping("/reports/profit-and-loss")
    @PreAuthorize("hasAuthority('FINANCE:VIEW')")
    public FinanceReportService.ProfitAndLoss profitAndLoss(@RequestParam List<String> periods) {
        return reports.profitAndLoss(periods.stream().map(FinanceReportController::parsePeriod).toList());
    }

    @GetMapping("/reports/balance-sheet")
    @PreAuthorize("hasAuthority('FINANCE:VIEW')")
    public FinanceReportService.BalanceSheet balanceSheet(@RequestParam(required = false) LocalDate asOf) {
        return reports.balanceSheet(asOf);
    }

    @GetMapping("/reports/cash-flow")
    @PreAuthorize("hasAuthority('FINANCE:VIEW')")
    public FinanceReportService.CashFlow cashFlow(@RequestParam LocalDate from, @RequestParam LocalDate to) {
        return reports.cashFlow(new Period(from, to));
    }

    @GetMapping("/reports/trial-balance")
    @PreAuthorize("hasAuthority('FINANCE:VIEW')")
    public FinanceReportService.TrialBalance trialBalance(@RequestParam(required = false) LocalDate asOf) {
        return reports.trialBalance(asOf);
    }

    @GetMapping("/reports/sales-by-item")
    @PreAuthorize("hasAuthority('FINANCE:VIEW')")
    public FinanceReportService.SalesReport salesByItem(@RequestParam LocalDate from, @RequestParam LocalDate to) {
        return reports.salesByItem(new Period(from, to));
    }

    @GetMapping("/reports/sales-by-customer")
    @PreAuthorize("hasAuthority('FINANCE:VIEW')")
    public FinanceReportService.SalesReport salesByCustomer(@RequestParam LocalDate from, @RequestParam LocalDate to) {
        return reports.salesByCustomer(new Period(from, to));
    }

    @GetMapping("/reports/sales-register")
    @PreAuthorize("hasAuthority('FINANCE:VIEW')")
    public FinanceReportService.SalesRegister salesRegister(@RequestParam LocalDate from, @RequestParam LocalDate to) {
        return reports.salesRegister(new Period(from, to));
    }

    @GetMapping("/reports/payments")
    @PreAuthorize("hasAuthority('FINANCE:VIEW')")
    public FinanceReportService.PaymentsReport payments(
            @RequestParam LocalDate from, @RequestParam LocalDate to, @RequestParam FinanceReportService.Direction direction) {
        return reports.payments(new Period(from, to), direction);
    }

    @GetMapping("/accounts/{id}/movements")
    @PreAuthorize("hasAuthority('FINANCE:VIEW')")
    public FinanceReportService.AccountMovements movements(@PathVariable UUID id, @RequestParam LocalDate from, @RequestParam LocalDate to) {
        return reports.movements(id, new Period(from, to));
    }

    @GetMapping("/payables-aging")
    @PreAuthorize("hasAuthority('FINANCE:VIEW')")
    public FinanceReportService.Aging payablesAging() {
        return reports.payablesAging();
    }

    @GetMapping("/receivables-aging")
    @PreAuthorize("hasAuthority('FINANCE:VIEW')")
    public FinanceReportService.Aging receivablesAging() {
        return reports.receivablesAging();
    }

    @GetMapping("/seasons")
    @PreAuthorize("hasAuthority('FINANCE:VIEW')")
    public List<SeasonService.SeasonView> listSeasons() {
        return seasons.list();
    }

    @PostMapping("/seasons")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('FINANCE:ADMIN')")
    public SeasonService.SeasonView createSeason(@Valid @RequestBody SeasonService.SaveSeasonCommand cmd) {
        return seasons.create(cmd);
    }

    @PutMapping("/seasons/{id}")
    @PreAuthorize("hasAuthority('FINANCE:ADMIN')")
    public SeasonService.SeasonView updateSeason(@PathVariable UUID id, @Valid @RequestBody SeasonService.SaveSeasonCommand cmd) {
        return seasons.update(id, cmd);
    }

    @DeleteMapping("/seasons/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('FINANCE:ADMIN')")
    public void deleteSeason(@PathVariable UUID id) {
        seasons.delete(id);
    }

    private static Period parsePeriod(String text) {
        String[] dates = text.split("/", -1);
        try {
            if (dates.length == 2) {
                return new Period(LocalDate.parse(dates[0].trim()), LocalDate.parse(dates[1].trim()));
            }
        } catch (DateTimeException e) {
            // The same message applies to a wrong number of dates.
        }
        throw new ValidationException("Write each period as start/end, for example 2026-04-01/2026-04-30");
    }
}
