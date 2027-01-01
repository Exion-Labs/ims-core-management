package com.ims.accounting.application;

import com.ims.common.maintenance.PausedDuringMaintenance;
import com.ims.accounting.domain.model.AccountRole;
import com.ims.accounting.infrastructure.persistence.AccountingSettingsRepository;
import com.ims.accounting.infrastructure.persistence.JournalLineRepository;
import com.ims.accounting.domain.model.AccountingSettings;
import com.ims.common.audit.AuditContext;
import com.ims.common.outbox.OutboxWriter;
import com.ims.config.tenant.TenantContext;
import com.ims.identity.spi.TenantReadPort;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Compares the ledger with the operational records. Differences are reported and never corrected. */
@Service
public class ReconciliationService {

    public static final String EVENT_DIFFERENCE = "finance.ledger_difference";

    private static final Logger log = LoggerFactory.getLogger(ReconciliationService.class);
    private static final Set<AccountRole> CHECKED = EnumSet.of(AccountRole.INVENTORY, AccountRole.ACCOUNTS_RECEIVABLE,
            AccountRole.CUSTOMER_ADVANCES, AccountRole.CUSTOMER_CREDIT, AccountRole.ACCOUNTS_PAYABLE,
            AccountRole.SUPPLIER_ADVANCES, AccountRole.SUPPLIER_CREDIT);

    /**
     * @param expected the balance calculated from the operational records; positive for a debit balance
     * @param ledger   the balance in the ledger
     */
    public record Difference(String account, UUID orderId, UUID partnerId, String reference, BigDecimal expected, BigDecimal ledger) {}

    public record ReconciliationView(boolean started, Instant checkedAt, List<Difference> differences) {}

    /** Balances are compared by order, or by partner when no order is concerned. */
    private record Key(AccountRole account, UUID orderId, UUID partnerId) {
        static Key of(AccountRole account, UUID orderId, UUID partnerId) {
            return switch (account) {
                case INVENTORY -> new Key(account, null, null);
                case CUSTOMER_CREDIT, SUPPLIER_CREDIT -> new Key(account, null, partnerId);
                default -> new Key(account, orderId, orderId == null ? partnerId : null);
            };
        }
    }

    private final AccountingSettingsRepository settingsRepository;
    private final JournalLineRepository lineRepository;
    private final CurrentBalances currentBalances;
    private final PartnerNames partnerNames;
    private final TenantReadPort tenants;
    private final OutboxWriter outbox;
    private final TransactionTemplate snapshot;
    private final TransactionTemplate transaction;

    ReconciliationService(AccountingSettingsRepository settingsRepository, JournalLineRepository lineRepository,
                          CurrentBalances currentBalances, PartnerNames partnerNames, TenantReadPort tenants, OutboxWriter outbox,
                          PlatformTransactionManager transactionManager) {
        this.settingsRepository = settingsRepository;
        this.lineRepository = lineRepository;
        this.currentBalances = currentBalances;
        this.partnerNames = partnerNames;
        this.tenants = tenants;
        this.outbox = outbox;
        this.transaction = new TransactionTemplate(transactionManager);
        // One snapshot for all queries, so an action saved during the check does not appear as a difference.
        this.snapshot = new TransactionTemplate(transactionManager);
        this.snapshot.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        this.snapshot.setReadOnly(true);
    }

    public ReconciliationView check() {
        return snapshot.execute(status -> {
            boolean started = settingsRepository.findAll().stream().anyMatch(AccountingSettings::isStarted);
            return new ReconciliationView(started, Instant.now(), started ? differences() : List.of());
        });
    }

    private List<Difference> differences() {
        Map<Key, BigDecimal> expected = new LinkedHashMap<>();
        Map<Key, String> references = new HashMap<>();
        for (CurrentBalances.Item item : currentBalances.items()) {
            Key key = Key.of(item.account(), item.orderId(), item.partnerId());
            expected.merge(key, item.amount(), BigDecimal::add);
            if (item.orderId() != null) {
                references.put(key, item.reference());
            }
        }
        Map<Key, BigDecimal> ledger = new LinkedHashMap<>();
        lineRepository.balancesByParty(CHECKED).forEach(b -> ledger.merge(Key.of(b.role(), b.orderId(), b.partnerId()), b.net(), BigDecimal::add));

        List<Key> different = Stream.concat(expected.keySet().stream(), ledger.keySet().stream()).distinct()
                .filter(k -> amount(expected, k).compareTo(amount(ledger, k)) != 0).toList();
        Map<UUID, String> names = partnerNames.of(different.stream().map(Key::partnerId));
        List<Difference> result = different.stream().map(k -> new Difference(k.account().accountName(), k.orderId(), k.partnerId(),
                references.getOrDefault(k, names.get(k.partnerId())), amount(expected, k), amount(ledger, k))).collect(Collectors.toList());
        BigDecimal unbalanced = lineRepository.netOfAllLines();
        if (unbalanced.signum() != 0) {
            result.add(new Difference("Total debits less total credits", null, null, null, BigDecimal.ZERO, unbalanced));
        }
        return result;
    }

    private static BigDecimal amount(Map<Key, BigDecimal> balances, Key key) {
        return balances.getOrDefault(key, BigDecimal.ZERO);
    }

    @Scheduled(cron = "${ims.finance.reconciliation-cron:0 45 2 * * *}")
    @PausedDuringMaintenance
    public void checkAllTenants() {
        for (TenantReadPort.TenantSummary tenant : tenants.findAll()) {
            try {
                TenantContext.runAs(tenant.id(), () -> AuditContext.callWith(AuditContext.Snapshot.systemJob("ReconciliationService"), () -> {
                    checkAndNotify(tenant.id());
                    return null;
                }));
            } catch (RuntimeException e) {
                log.error("The ledger check failed for tenant {}", tenant.id(), e);
            }
        }
    }

    /** The event names accounts and records but no amounts, because other staff and webhooks can receive it. */
    void checkAndNotify(UUID tenantId) {
        List<Difference> differences = check().differences();
        if (differences.isEmpty()) {
            return;
        }
        log.error("The ledger of tenant {} differs from the operational records: {}", tenantId, differences);
        String summary = differences.stream().limit(5).map(d -> d.reference() == null ? d.account() : d.account() + " (" + d.reference() + ")")
                .collect(Collectors.joining(", ")) + (differences.size() > 5 ? ", and " + (differences.size() - 5) + " more" : "");
        transaction.executeWithoutResult(status -> outbox.enqueue(EVENT_DIFFERENCE, "Ledger", tenantId,
                Map.of("count", differences.size(), "summary", summary)));
    }
}
