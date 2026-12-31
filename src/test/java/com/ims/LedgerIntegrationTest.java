package com.ims;

import com.ims.accounting.application.JournalDraft;
import com.ims.accounting.application.JournalPostingService;
import com.ims.accounting.application.LedgerSetupService;
import com.ims.accounting.domain.model.AccountRole;
import com.ims.accounting.domain.model.LedgerEvent;
import com.ims.config.tenant.TenantContext;
import com.ims.identity.spi.TenantProvisioningPort;
import com.ims.shared.exception.ConflictException;
import com.ims.shared.exception.ValidationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The database keeps every journal balanced and unchanged, and the posting service follows the dates of the books. */
@SpringBootTest
@Testcontainers
class LedgerIntegrationTest {

    private static final LocalDate START = LocalDate.of(2026, 4, 1);
    private static final LocalDate DAY = LocalDate.of(2026, 5, 10);

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @Autowired TenantProvisioningPort tenantProvisioningPort;
    @Autowired LedgerSetupService setup;
    @Autowired JournalPostingService posting;
    @Autowired JdbcTemplate jdbc;
    @Autowired TransactionTemplate transaction;

    private UUID tenant;

    @BeforeEach
    void setUp() {
        tenant = newTenant();
        startBooks(tenant);
    }

    @Test
    void setupCreatesOneAccountForEachRoleAndCanBeRepeated() {
        TenantContext.runAs(tenant, setup::prepare);
        int equipment = 1; // its account is also a system account
        assertThat(count("expense_categories")).isGreaterThan(equipment);
        assertThat(count("gl_accounts")).isEqualTo(AccountRole.values().length + count("expense_categories") - equipment);
        assertThat(count("accounting_settings")).isEqualTo(1);
    }

    @Test
    void booksCannotStartForATenantRegisteredForVatOrWithoutAnAnswer() {
        UUID other = newTenant();
        TenantContext.runAs(other, setup::prepare);
        for (String vat : new String[]{"true", "null"}) {
            assertThatThrownBy(() -> jdbc.update("update accounting_settings set activated_at = now(), books_start_date = ?, "
                    + "vat_registered = " + vat + " where tenant_id = ?", START, other))
                    .hasStackTraceContaining("chk_accounting_activation");
        }
    }

    @Test
    void postsABalancedJournalAndReversesItOnlyOnce() {
        post(sale("ship-1", DAY, "150.25"));
        assertThat(balance(AccountRole.ACCOUNTS_RECEIVABLE)).isEqualByComparingTo("150.25");
        assertThat(balance(AccountRole.SALES)).isEqualByComparingTo("-150.25");

        assertThatThrownBy(() -> reverse("ship-1", "undo-early", DAY.minusDays(1))).isInstanceOf(ValidationException.class);
        reverse("ship-1", "undo-1", DAY.plusDays(3));
        assertThat(balance(AccountRole.ACCOUNTS_RECEIVABLE)).isEqualByComparingTo("0");
        assertThat(balance(AccountRole.SALES)).isEqualByComparingTo("0");
        assertThat(count("gl_journals")).isEqualTo(2);

        assertThatThrownBy(() -> reverse("ship-1", "undo-2", DAY.plusDays(3))).isInstanceOf(ConflictException.class);
        assertThatThrownBy(() -> reverse("undo-1", "undo-3", DAY.plusDays(3))).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> reverse("unknown", "undo-4", DAY)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void zeroLinesAreLeftOutAndAnEventWithoutAnAmountPostsNothing() {
        JournalDraft draft = sale("ship-1", DAY, "10");
        draft.add(AccountRole.COST_OF_GOODS_SOLD, BigDecimal.ZERO, null, null);
        draft.add(AccountRole.INVENTORY, BigDecimal.ZERO, null, null);
        assertThat(post(draft)).isPresent();
        assertThat(count("gl_journal_lines")).isEqualTo(2);
        assertThat(post(sale("free", DAY, "0"))).isEmpty();
    }

    @Test
    void rejectsPostingRulesThatAreNotBalancedOrHaveInvalidAmounts() {
        assertThatThrownBy(() -> post(sale("a", DAY, "10").add(AccountRole.INVENTORY, BigDecimal.ONE, null, null)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("not balanced");
        assertThatThrownBy(() -> post(sale("b", DAY, "10.001"))).hasMessageContaining("invalid amount");
        assertThat(count("gl_journals")).isZero();
    }

    @Test
    void anotherTenantsAccountCannotBeUsed() {
        UUID other = newTenant();
        startBooks(other);
        UUID foreign = jdbc.queryForObject("select id from gl_accounts where tenant_id = ? and role = 'INVENTORY'", UUID.class, other);
        JournalDraft draft = draft("x", DAY).addMoney(foreign, BigDecimal.TEN, null, null, null)
                .add(AccountRole.SALES, BigDecimal.TEN.negate(), null, null);
        assertThatThrownBy(() -> post(draft)).hasStackTraceContaining("fk_gl_line_account");
    }

    @Test
    void postsNothingBeforeTheBooksStart() {
        UUID other = newTenant();
        assertThat(postAs(other, sale("x", DAY, "10"))).isEmpty();
        TenantContext.runAs(other, setup::prepare);
        assertThat(postAs(other, sale("x", DAY, "10"))).isEmpty();
        assertThat(jdbc.queryForObject("select count(*) from gl_journals where tenant_id = ?", Integer.class, other)).isZero();
    }

    @Test
    void rejectsDatesBeforeTheStartAndInAClosedPeriod() {
        jdbc.update("update accounting_settings set closed_through_date = ? where tenant_id = ?", LocalDate.of(2026, 4, 30), tenant);
        assertThatThrownBy(() -> post(sale("a", START.minusDays(1), "10")))
                .isInstanceOf(ValidationException.class).hasMessageContaining("2026-04-01");
        assertThatThrownBy(() -> post(sale("b", LocalDate.of(2026, 4, 30), "10")))
                .isInstanceOf(ValidationException.class).hasMessageContaining("closed through 2026-04-30");
        assertThat(post(sale("c", LocalDate.of(2026, 5, 1), "10"))).isPresent();
    }

    @Test
    void requiresTheTransactionOfTheBusinessActionAndIsCancelledWithIt() {
        assertThatThrownBy(() -> TenantContext.runAs(tenant, () -> posting.post(sale("a", DAY, "10"))))
                .isInstanceOf(IllegalTransactionStateException.class);
        assertThatThrownBy(() -> TenantContext.runAs(tenant, () -> transaction.executeWithoutResult(s -> {
            posting.post(sale("b", DAY, "10"));
            throw new IllegalArgumentException("business failure");
        }))).isInstanceOf(IllegalArgumentException.class);
        assertThat(count("gl_journals")).isZero();
    }

    @Test
    void oneEventCreatesOneJournalEvenWhenPostedAtTheSameTime() throws Exception {
        post(sale("ship-1", DAY, "10"));
        assertThatThrownBy(() -> post(sale("ship-1", DAY, "10"))).isInstanceOf(IllegalStateException.class);

        CountDownLatch posted = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CompletableFuture<Void> first = postAndHold("ship-2", posted, release);
        assertThat(posted.await(20, TimeUnit.SECONDS)).isTrue();
        CompletableFuture<Object> second = CompletableFuture.supplyAsync(() -> post(sale("ship-2", DAY, "10")));
        assertThatThrownBy(() -> second.get(1, TimeUnit.SECONDS)).isInstanceOf(TimeoutException.class);
        release.countDown();
        first.get(20, TimeUnit.SECONDS);
        assertThatThrownBy(() -> second.get(20, TimeUnit.SECONDS)).hasStackTraceContaining("gl_journals_tenant_id_event_key_key");
        assertThat(count("gl_journals")).isEqualTo(2);
    }

    @Test
    void closingAPeriodWaitsForPostingsInProgress() throws Exception {
        CountDownLatch posted = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CompletableFuture<Void> shipping = postAndHold("ship-1", posted, release);
        assertThat(posted.await(20, TimeUnit.SECONDS)).isTrue();
        assertThat(post(sale("parallel", DAY, "10"))).as("postings do not wait for each other").isPresent();

        CompletableFuture<Integer> closing = CompletableFuture.supplyAsync(() -> jdbc.update(
                "update accounting_settings set closed_through_date = ? where tenant_id = ?", DAY, tenant));
        assertThatThrownBy(() -> closing.get(1, TimeUnit.SECONDS)).isInstanceOf(TimeoutException.class);
        release.countDown();
        shipping.get(20, TimeUnit.SECONDS);
        assertThat(closing.get(20, TimeUnit.SECONDS)).isEqualTo(1);
        assertThatThrownBy(() -> post(sale("late", DAY, "10"))).isInstanceOf(ValidationException.class);
    }

    @Test
    void databaseRejectsInvalidJournals() {
        assertThatThrownBy(() -> insert(2, "10", "10", "9")).hasStackTraceContaining("is not balanced");
        assertThatThrownBy(() -> insert(1, "10", "10")).hasStackTraceContaining("chk_gl_journal_totals");
        assertThatThrownBy(() -> insert(2, "10", "10")).hasStackTraceContaining("is not balanced");
        assertThatThrownBy(() -> insert(2, "10")).hasStackTraceContaining("is not balanced");
        assertThatThrownBy(() -> insert(3, "10", "10", "10", "0")).hasStackTraceContaining("chk_gl_line_side");
        assertThat(count("gl_journals")).isZero();
    }

    @Test
    void databaseRejectsChangesToAPostedJournal() {
        UUID journal = insert(2, "10", "10", "10");
        for (String sql : new String[]{
                "update gl_journals set description = 'x' where id = ?", "delete from gl_journals where id = ?",
                "update gl_journal_lines set debit = debit + 1 where journal_id = ?", "delete from gl_journal_lines where journal_id = ?"}) {
            assertThatThrownBy(() -> jdbc.update(sql, journal)).hasStackTraceContaining("cannot be changed or deleted");
        }
        assertThatThrownBy(() -> transaction.executeWithoutResult(s -> {
            line(journal, "5", "0");
            line(journal, "0", "5");
        })).as("balanced lines added later").hasStackTraceContaining("is not balanced");
    }

    /** Inserts a journal directly. The first amount is the debit line and the following amounts are credit lines. */
    private UUID insert(int lineCount, String total, String... amounts) {
        UUID journal = UUID.randomUUID();
        transaction.executeWithoutResult(s -> {
            jdbc.update("insert into gl_journals (id, tenant_id, accounting_date, event_type, source_type, source_id, event_key, "
                            + "description, line_count, total_amount) values (?, ?, ?, 'TEST', 'TEST', ?, ?, 'Test', ?, ?)",
                    journal, tenant, DAY, journal, journal.toString(), lineCount, new BigDecimal(total));
            for (int i = 0; i < amounts.length; i++) {
                line(journal, i == 0 ? amounts[i] : "0", i == 0 ? "0" : amounts[i]);
            }
        });
        return journal;
    }

    private void line(UUID journal, String debit, String credit) {
        jdbc.update("insert into gl_journal_lines (id, tenant_id, journal_id, account_id, debit, credit) "
                        + "select ?, tenant_id, ?, id, ?, ? from gl_accounts where tenant_id = ? and role = 'INVENTORY'",
                UUID.randomUUID(), journal, new BigDecimal(debit), new BigDecimal(credit), tenant);
    }

    private CompletableFuture<Void> postAndHold(String key, CountDownLatch posted, CountDownLatch release) {
        return CompletableFuture.runAsync(() -> TenantContext.runAs(tenant, () -> transaction.executeWithoutResult(s -> {
            posting.post(sale(key, DAY, "10"));
            posted.countDown();
            try {
                release.await(30, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        })));
    }

    private Optional<UUID> post(JournalDraft draft) {
        return postAs(tenant, draft);
    }

    private Optional<UUID> postAs(UUID tenantId, JournalDraft draft) {
        return TenantContext.callUncheckedAs(tenantId, () -> transaction.execute(s -> posting.post(draft)));
    }

    private void reverse(String original, String key, LocalDate date) {
        TenantContext.runAs(tenant, () -> transaction.executeWithoutResult(s -> posting.reverse(original, key, date, "Undo")));
    }

    private static JournalDraft draft(String key, LocalDate date) {
        return new JournalDraft(date, LedgerEvent.GOODS_SHIPPED, "SALES_SHIPMENT", UUID.randomUUID(), key, "Shipment");
    }

    private static JournalDraft sale(String key, LocalDate date, String amount) {
        return draft(key, date).add(AccountRole.ACCOUNTS_RECEIVABLE, new BigDecimal(amount), null, null)
                .add(AccountRole.SALES, new BigDecimal(amount).negate(), null, null);
    }

    private BigDecimal balance(AccountRole role) {
        return jdbc.queryForObject("select coalesce(sum(l.debit - l.credit), 0) from gl_journal_lines l "
                + "join gl_accounts a on a.id = l.account_id where a.tenant_id = ? and a.role = ?", BigDecimal.class, tenant, role.name());
    }

    private int count(String table) {
        return jdbc.queryForObject("select count(*) from " + table + " where tenant_id = ?", Integer.class, tenant);
    }

    private UUID newTenant() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        tenantProvisioningPort.registerTenant(new TenantProvisioningPort.ProvisionTenantCommand(
                "Ledger " + suffix, "ledger-" + suffix, "ledger-" + suffix + "@example.com", "Owner",
                "Password123!", "LKR", "Asia/Colombo", "ENTERPRISE"), true);
        return jdbc.queryForObject("select id from tenants where slug = ?", UUID.class, "ledger-" + suffix);
    }

    private void startBooks(UUID tenantId) {
        TenantContext.runAs(tenantId, setup::prepare);
        jdbc.update("update accounting_settings set vat_registered = false, books_start_date = ?, activated_at = now() where tenant_id = ?",
                START, tenantId);
    }
}
