package com.ims.accounting.application;

import com.ims.accounting.domain.model.AccountRole;
import com.ims.accounting.domain.model.AccountType;
import com.ims.accounting.domain.model.AccountingSettings;
import com.ims.accounting.domain.model.CashFlowCategory;
import com.ims.accounting.domain.model.LedgerAccount;
import com.ims.accounting.domain.model.LedgerEvent;
import com.ims.accounting.domain.model.MoneyAccount;
import com.ims.accounting.infrastructure.persistence.AccountingSettingsRepository;
import com.ims.accounting.infrastructure.persistence.JournalLineRepository;
import com.ims.accounting.infrastructure.persistence.JournalLineRepository.AccountTotal;
import com.ims.accounting.infrastructure.persistence.JournalLineRepository.Movement;
import com.ims.accounting.infrastructure.persistence.JournalLineRepository.RoleTotal;
import com.ims.accounting.infrastructure.persistence.LedgerAccountRepository;
import com.ims.accounting.infrastructure.persistence.MoneyAccountRepository;
import com.ims.accounting.spi.BalanceSource;
import com.ims.accounting.spi.SoldGoodsPort;
import com.ims.catalog.spi.CatalogReadPort;
import com.ims.common.time.BusinessDateService;
import com.ims.shared.Money;
import com.ims.shared.PaymentTermsUtils;
import com.ims.shared.exception.BusinessRuleException;
import com.ims.shared.exception.ResourceNotFoundException;
import com.ims.shared.exception.ValidationException;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BinaryOperator;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Reports read from the ledger. Each report uses one snapshot, so its figures agree with each other even while other
 * users are working.
 */
@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class FinanceReportService {

    private static final int MAX_ROWS = 5_000;
    private static final int MAX_PERIODS = 12;
    private static final LocalDate EARLIEST = LocalDate.of(1900, 1, 1);
    private static final List<AccountRole> SALES_ROLES = List.of(AccountRole.SALES, AccountRole.SALES_RETURNS, AccountRole.COST_OF_GOODS_SOLD);

    public record Period(LocalDate from, LocalDate to) {
        public Period {
            if (to.isBefore(from)) {
                throw new ValidationException("The end of the period cannot be earlier than its start");
            }
        }
    }

    /** @param amounts one amount for each period, in the same order */
    public record ProfitLine(UUID accountId, String name, List<BigDecimal> amounts) {}

    /**
     * Profit is shown before depreciation, which is not calculated.
     *
     * @param ordersWithoutCost orders shipped in any of the periods whose cost is not known yet; profit is overstated until
     *                          the cost is entered
     */
    public record ProfitAndLoss(
            LocalDate booksStartDate, List<Period> periods,
            List<BigDecimal> sales, List<BigDecimal> salesReturns, List<BigDecimal> netSales,
            List<BigDecimal> costOfGoodsSold, List<BigDecimal> grossProfit,
            List<ProfitLine> otherCosts, List<ProfitLine> expenses, List<BigDecimal> totalExpenses,
            List<ProfitLine> otherIncome, List<BigDecimal> netProfit, List<String> ordersWithoutCost
    ) {}

    public record AccountAmount(UUID accountId, String code, String name, BigDecimal amount) {}

    /** @param earlierProfit profit of earlier financial years since the books started */
    public record BalanceSheet(
            LocalDate asOf, LocalDate booksStartDate, List<AccountAmount> assets, BigDecimal totalAssets,
            List<AccountAmount> liabilities, BigDecimal totalLiabilities, List<AccountAmount> equity,
            BigDecimal earlierProfit, BigDecimal currentYearProfit, BigDecimal totalEquity, boolean balanced
    ) {}

    public record CashFlowLine(CashFlowCategory category, LedgerEvent event, BigDecimal amount) {}

    public record MoneyAccountFlow(UUID id, String name, UUID ledgerAccountId, BigDecimal opening, BigDecimal closing) {}

    /** @param openingBalances the amounts counted when the books started, when that date is in the period */
    public record CashFlow(
            Period period, BigDecimal openingCash, BigDecimal openingBalances, List<CashFlowLine> lines,
            Map<CashFlowCategory, BigDecimal> totals, BigDecimal closingCash, List<MoneyAccountFlow> accounts, boolean balanced
    ) {}

    public record TrialBalanceLine(UUID accountId, String code, String name, AccountType type, BigDecimal debit, BigDecimal credit) {}

    public record TrialBalance(LocalDate asOf, List<TrialBalanceLine> lines, BigDecimal totalDebit, BigDecimal totalCredit) {}

    /** @param balance the balance after the entry, positive for a debit balance */
    public record MovementView(
            UUID journalId, LocalDate date, LedgerEvent event, String sourceType, UUID sourceId, String description,
            UUID partnerId, String partnerName, BigDecimal debit, BigDecimal credit, BigDecimal balance
    ) {}

    public record AccountMovements(
            UUID accountId, String code, String name, Period period, BigDecimal opening, List<MovementView> movements, BigDecimal closing
    ) {}

    /** @param marginPercent null when there are no net sales */
    public record SalesTotal(UUID id, String code, String name, BigDecimal sales, BigDecimal salesReturns, BigDecimal netSales, BigDecimal cost,
                             BigDecimal grossProfit, BigDecimal marginPercent) {}

    /** The totals equal the same lines of the profit and loss for the period. */
    public record SalesReport(Period period, List<SalesTotal> rows, SalesTotal total) {}

    public record SalesRegisterRow(
            UUID journalId, LocalDate date, LedgerEvent event, String sourceType, UUID sourceId, String description,
            UUID customerId, String customerName, BigDecimal netSales, BigDecimal cost, BigDecimal grossProfit
    ) {}

    public record SalesRegister(Period period, List<SalesRegisterRow> rows, BigDecimal netSales, BigDecimal cost, BigDecimal grossProfit) {}

    public enum Direction { RECEIVED, MADE }

    /** @param amount negative when an earlier payment was voided */
    public record PaymentRow(
            UUID journalId, LocalDate date, LedgerEvent event, String sourceType, UUID sourceId, String description,
            UUID partnerId, String partnerName, String moneyAccount, BigDecimal amount
    ) {}

    public record PaymentsReport(Period period, Direction direction, List<PaymentRow> rows, BigDecimal total) {}

    /** @param daysOverdue 0 when it is not due yet */
    public record AgingDocument(BalanceSource.Kind kind, UUID documentId, String reference, LocalDate dueDate, long daysOverdue, BigDecimal amount) {}

    /** @param credits advances and return credit that can be set against the amount owed */
    public record AgingRow(
            UUID partnerId, String partnerName, BigDecimal current, BigDecimal days1To30, BigDecimal days31To60, BigDecimal days61Plus,
            BigDecimal total, BigDecimal credits, List<AgingDocument> documents
    ) {}

    /** @param total equals the balance of accounts payable or accounts receivable in the ledger */
    public record Aging(LocalDate asOf, List<AgingRow> rows, BigDecimal total, BigDecimal totalCredits) {}

    private final AccountingSettingsRepository settingsRepository;
    private final LedgerAccountRepository accountRepository;
    private final MoneyAccountRepository moneyAccountRepository;
    private final JournalLineRepository lineRepository;
    private final CurrentBalances currentBalances;
    private final PartnerNames partnerNames;
    private final CatalogReadPort catalog;
    private final SoldGoodsPort soldGoods;
    private final BusinessDateService businessDates;

    FinanceReportService(AccountingSettingsRepository settingsRepository, LedgerAccountRepository accountRepository,
                         MoneyAccountRepository moneyAccountRepository, JournalLineRepository lineRepository, CurrentBalances currentBalances,
                         PartnerNames partnerNames, CatalogReadPort catalog, SoldGoodsPort soldGoods, BusinessDateService businessDates) {
        this.settingsRepository = settingsRepository;
        this.accountRepository = accountRepository;
        this.moneyAccountRepository = moneyAccountRepository;
        this.lineRepository = lineRepository;
        this.currentBalances = currentBalances;
        this.partnerNames = partnerNames;
        this.catalog = catalog;
        this.soldGoods = soldGoods;
        this.businessDates = businessDates;
    }

    /** Several periods are shown side by side, for example a month and the month before, or one season and another. */
    public ProfitAndLoss profitAndLoss(List<Period> periods) {
        AccountingSettings settings = requireStarted();
        if (periods.isEmpty() || periods.size() > MAX_PERIODS) {
            throw new ValidationException("Select 1 to " + MAX_PERIODS + " periods");
        }
        List<Map<UUID, BigDecimal>> totals = periods.stream().map(p -> net(p.from(), p.to())).toList();
        List<LedgerAccount> accounts = accountRepository.findAllByOrderByCodeAsc();

        List<BigDecimal> sales = negate(role(accounts, totals, AccountRole.SALES));
        List<BigDecimal> returns = role(accounts, totals, AccountRole.SALES_RETURNS);
        List<BigDecimal> cost = role(accounts, totals, AccountRole.COST_OF_GOODS_SOLD);
        List<BigDecimal> netSales = combine(sales, returns, BigDecimal::subtract);
        List<BigDecimal> grossProfit = combine(netSales, cost, BigDecimal::subtract);
        List<ProfitLine> otherCosts = lines(accounts, totals, a -> a.getType() == AccountType.EXPENSE && a.getRole() != null
                && a.getRole() != AccountRole.COST_OF_GOODS_SOLD && a.getRole() != AccountRole.INTEREST_EXPENSE, false);
        List<ProfitLine> expenses = lines(accounts, totals, a -> a.getType() == AccountType.EXPENSE
                && (a.getRole() == null || a.getRole() == AccountRole.INTEREST_EXPENSE), false);
        List<ProfitLine> otherIncome = lines(accounts, totals, a -> a.getType() == AccountType.INCOME
                && a.getRole() != AccountRole.SALES && a.getRole() != AccountRole.SALES_RETURNS, true);
        List<BigDecimal> totalExpenses = combine(sum(otherCosts, periods.size()), sum(expenses, periods.size()), BigDecimal::add);
        List<BigDecimal> netProfit = combine(combine(grossProfit, sum(otherIncome, periods.size()), BigDecimal::add), totalExpenses,
                BigDecimal::subtract);
        List<String> withoutCost = periods.stream()
                .filter(p -> !p.to().isBefore(settings.getBooksStartDate()))
                .flatMap(p -> soldGoods.findOrdersWithoutCost(later(p.from(), settings.getBooksStartDate()), p.to()).stream())
                .distinct().sorted().toList();
        return new ProfitAndLoss(settings.getBooksStartDate(), periods, sales, returns, netSales, cost, grossProfit, otherCosts, expenses,
                totalExpenses, otherIncome, netProfit, withoutCost);
    }

    public BalanceSheet balanceSheet(LocalDate requested) {
        AccountingSettings settings = requireStarted();
        LocalDate asOf = businessDates.resolveDate(requested, "asOf");
        Map<UUID, BigDecimal> balances = net(EARLIEST, asOf);
        List<LedgerAccount> accounts = accountRepository.findAllByOrderByCodeAsc();
        List<AccountAmount> assets = amounts(accounts, balances, AccountType.ASSET);
        List<AccountAmount> liabilities = amounts(accounts, balances, AccountType.LIABILITY);
        List<AccountAmount> equity = amounts(accounts, balances, AccountType.EQUITY);
        BigDecimal profit = profit(accounts, balances);
        BigDecimal currentYear = profit(accounts, net(financialYearStart(asOf, settings.getFinancialYearStartMonth()), asOf));
        BigDecimal totalAssets = total(assets);
        BigDecimal totalLiabilities = total(liabilities);
        BigDecimal totalEquity = total(equity).add(profit);
        return new BalanceSheet(asOf, settings.getBooksStartDate(), assets, totalAssets, liabilities, totalLiabilities, equity,
                profit.subtract(currentYear), currentYear, totalEquity, totalAssets.compareTo(totalLiabilities.add(totalEquity)) == 0);
    }

    /** Checks not yet cleared count as cash. Transfers between accounts are not shown, because they do not change the total. */
    public CashFlow cashFlow(Period period) {
        requireStarted();
        Map<UUID, BigDecimal> before = net(EARLIEST, period.from().minusDays(1));
        Map<UUID, BigDecimal> after = net(EARLIEST, period.to());
        List<MoneyAccountFlow> accounts = moneyAccountRepository.findAll().stream()
                .sorted(Comparator.comparing(MoneyAccount::getKind).thenComparing(MoneyAccount::getName))
                .map(a -> new MoneyAccountFlow(a.getId(), a.getName(), a.getLedgerAccountId(), amount(before, a.getLedgerAccountId()),
                        amount(after, a.getLedgerAccountId()))).toList();
        BigDecimal opening = accounts.stream().map(MoneyAccountFlow::opening).reduce(Money.ZERO, BigDecimal::add);
        BigDecimal closing = accounts.stream().map(MoneyAccountFlow::closing).reduce(Money.ZERO, BigDecimal::add);
        List<UUID> ledgerAccounts = accounts.stream().map(MoneyAccountFlow::ledgerAccountId).toList();
        BigDecimal counted = lineRepository.netOfEvent(LedgerEvent.OPENING_BALANCES, ledgerAccounts, period.from(), period.to());

        List<CashFlowLine> lines = lineRepository.moneyFlows(period.from(), period.to()).stream()
                .filter(f -> f.net().signum() != 0).map(f -> new CashFlowLine(f.category(), f.event(), f.net()))
                .sorted(Comparator.comparing(CashFlowLine::category).thenComparing(CashFlowLine::event)).toList();
        Map<CashFlowCategory, BigDecimal> totals = new EnumMap<>(CashFlowCategory.class);
        for (CashFlowCategory category : CashFlowCategory.values()) {
            totals.put(category, lines.stream().filter(l -> l.category() == category).map(CashFlowLine::amount).reduce(Money.ZERO, BigDecimal::add));
        }
        BigDecimal explained = totals.values().stream().reduce(opening.add(counted), BigDecimal::add);
        return new CashFlow(period, opening, Money.round(counted), lines, totals, closing, accounts, explained.compareTo(closing) == 0);
    }

    public TrialBalance trialBalance(LocalDate requested) {
        requireStarted();
        LocalDate asOf = businessDates.resolveDate(requested, "asOf");
        Map<UUID, BigDecimal> balances = net(EARLIEST, asOf);
        List<TrialBalanceLine> lines = accountRepository.findAllByOrderByCodeAsc().stream()
                .filter(a -> amount(balances, a.getId()).signum() != 0)
                .map(a -> new TrialBalanceLine(a.getId(), a.getCode(), a.getName(), a.getType(),
                        amount(balances, a.getId()).max(Money.ZERO), amount(balances, a.getId()).negate().max(Money.ZERO))).toList();
        return new TrialBalance(asOf, lines, lines.stream().map(TrialBalanceLine::debit).reduce(Money.ZERO, BigDecimal::add),
                lines.stream().map(TrialBalanceLine::credit).reduce(Money.ZERO, BigDecimal::add));
    }

    public AccountMovements movements(UUID accountId, Period period) {
        LedgerAccount account = accountRepository.findById(accountId).orElseThrow(() -> new ResourceNotFoundException("Account not found"));
        BigDecimal opening = amount(net(EARLIEST, period.from().minusDays(1)), accountId);
        List<Movement> movements = fetch(List.of(accountId), period);
        Map<UUID, String> names = partnerNames.of(movements.stream().map(m -> m.line().getPartnerId()));
        List<MovementView> views = new ArrayList<>();
        BigDecimal balance = opening;
        for (Movement m : movements) {
            balance = balance.add(m.line().getDebit()).subtract(m.line().getCredit());
            views.add(new MovementView(m.journal().getId(), m.journal().getAccountingDate(), m.journal().getEventType(),
                    m.journal().getSourceType(), m.journal().getSourceId(), m.journal().getDescription(), m.line().getPartnerId(),
                    names.get(m.line().getPartnerId()), m.line().getDebit(), m.line().getCredit(), balance));
        }
        return new AccountMovements(accountId, account.getCode(), account.getName(), period, opening, views, balance);
    }

    /** Price reductions concern a whole order, so they appear in one row without an item. */
    public SalesReport salesByItem(Period period) {
        requireStarted();
        Map<UUID, List<RoleTotal>> byPart = group(lineRepository.totalsByPart(SALES_ROLES, period.from(), period.to()));
        var parts = catalog.getPartSummaries(byPart.keySet().stream().filter(Objects::nonNull).toList());
        return salesReport(period, byPart, id -> parts.containsKey(id) ? parts.get(id).ipn() : null,
                id -> parts.containsKey(id) ? parts.get(id).name() : null);
    }

    public SalesReport salesByCustomer(Period period) {
        requireStarted();
        Map<UUID, List<RoleTotal>> byCustomer = group(lineRepository.totalsByPartner(SALES_ROLES, period.from(), period.to()));
        Map<UUID, String> names = partnerNames.of(byCustomer.keySet().stream());
        return salesReport(period, byCustomer, id -> null, names::get);
    }

    /** Every shipment, delivered service, return, and price reduction in the order of its date. */
    public SalesRegister salesRegister(Period period) {
        requireStarted();
        Map<AccountRole, LedgerAccount> accounts = accountRepository.findByRoleIsNotNull().stream()
                .collect(Collectors.toMap(LedgerAccount::getRole, Function.identity()));
        Map<UUID, List<Movement>> byJournal = fetch(SALES_ROLES.stream().map(r -> accounts.get(r).getId()).toList(), period).stream()
                .collect(Collectors.groupingBy(m -> m.journal().getId(), LinkedHashMap::new, Collectors.toList()));
        Map<UUID, String> names = partnerNames.of(byJournal.values().stream().flatMap(List::stream).map(m -> m.line().getPartnerId()));
        List<SalesRegisterRow> rows = byJournal.values().stream().map(lines -> {
            var journal = lines.getFirst().journal();
            UUID customer = lines.stream().map(m -> m.line().getPartnerId()).filter(Objects::nonNull).findFirst().orElse(null);
            BigDecimal netSales = Money.ZERO;
            BigDecimal cost = Money.ZERO;
            for (Movement m : lines) {
                BigDecimal net = m.line().getDebit().subtract(m.line().getCredit());
                if (m.role() == AccountRole.COST_OF_GOODS_SOLD) {
                    cost = cost.add(net);
                } else {
                    netSales = netSales.subtract(net);
                }
            }
            return new SalesRegisterRow(journal.getId(), journal.getAccountingDate(), journal.getEventType(), journal.getSourceType(),
                    journal.getSourceId(), journal.getDescription(), customer, names.get(customer), netSales, cost, netSales.subtract(cost));
        }).toList();
        BigDecimal netSales = rows.stream().map(SalesRegisterRow::netSales).reduce(Money.ZERO, BigDecimal::add);
        BigDecimal cost = rows.stream().map(SalesRegisterRow::cost).reduce(Money.ZERO, BigDecimal::add);
        return new SalesRegister(period, rows, netSales, cost, netSales.subtract(cost));
    }

    /** Money received or paid, except transfers between accounts and opening balances. A void reduces the original direction. */
    public PaymentsReport payments(Period period, Direction direction) {
        requireStarted();
        Map<UUID, String> accounts = moneyAccountRepository.findAll().stream()
                .collect(Collectors.toMap(MoneyAccount::getLedgerAccountId, MoneyAccount::getName));
        List<Movement> movements = fetch(accounts.keySet(), period).stream().filter(m -> m.line().getCashFlowCategory() != null)
                .filter(m -> isReceipt(m) == (direction == Direction.RECEIVED)).toList();
        Map<UUID, String> names = partnerNames.of(movements.stream().map(m -> m.line().getPartnerId()));
        List<PaymentRow> rows = movements.stream().map(m -> {
            BigDecimal received = m.line().getDebit().subtract(m.line().getCredit());
            return new PaymentRow(m.journal().getId(), m.journal().getAccountingDate(), m.journal().getEventType(), m.journal().getSourceType(),
                    m.journal().getSourceId(), m.journal().getDescription(), m.line().getPartnerId(), names.get(m.line().getPartnerId()),
                    accounts.get(m.line().getAccountId()), direction == Direction.RECEIVED ? received : received.negate());
        }).toList();
        return new PaymentsReport(period, direction, rows, rows.stream().map(PaymentRow::amount).reduce(Money.ZERO, BigDecimal::add));
    }

    public Aging payablesAging() {
        return aging(AccountRole.ACCOUNTS_PAYABLE, List.of(AccountRole.SUPPLIER_ADVANCES, AccountRole.SUPPLIER_CREDIT), -1);
    }

    public Aging receivablesAging() {
        return aging(AccountRole.ACCOUNTS_RECEIVABLE, List.of(AccountRole.CUSTOMER_ADVANCES, AccountRole.CUSTOMER_CREDIT), 1);
    }

    /** Today's balances. Each order counts for the goods already delivered or received, as in the balance sheet. */
    private Aging aging(AccountRole owed, List<AccountRole> credits, int sign) {
        requireStarted();
        LocalDate today = businessDates.today();
        List<CurrentBalances.Item> items = currentBalances.items().stream()
                .filter(i -> i.account() == owed || credits.contains(i.account())).toList();
        Map<UUID, String> names = partnerNames.of(items.stream().map(CurrentBalances.Item::partnerId));
        Map<UUID, List<CurrentBalances.Item>> byPartner = new LinkedHashMap<>();
        items.forEach(i -> byPartner.computeIfAbsent(i.partnerId(), k -> new ArrayList<>()).add(i));
        List<AgingRow> rows = byPartner.entrySet().stream().map(e -> agingRow(e.getKey(), names.get(e.getKey()), e.getValue(), owed, sign, today))
                .sorted(Comparator.comparing(AgingRow::total).reversed()).toList();
        return new Aging(today, rows, rows.stream().map(AgingRow::total).reduce(Money.ZERO, BigDecimal::add),
                rows.stream().map(AgingRow::credits).reduce(Money.ZERO, BigDecimal::add));
    }

    private static AgingRow agingRow(UUID partnerId, String name, List<CurrentBalances.Item> items, AccountRole owed, int sign, LocalDate today) {
        Map<PaymentTermsUtils.AgingBucket, BigDecimal> buckets = new EnumMap<>(PaymentTermsUtils.AgingBucket.class);
        BigDecimal total = Money.ZERO;
        BigDecimal credits = Money.ZERO;
        List<AgingDocument> documents = new ArrayList<>();
        for (CurrentBalances.Item item : items) {
            BigDecimal amount = sign > 0 ? item.amount() : item.amount().negate();
            if (item.account() != owed) {
                credits = credits.subtract(amount);
                continue;
            }
            long days = PaymentTermsUtils.daysOverdue(null, amount, item.dueDate(), today);
            buckets.merge(PaymentTermsUtils.classifyAgingBucket(days), amount, BigDecimal::add);
            total = total.add(amount);
            documents.add(new AgingDocument(item.kind(), item.documentId(), item.reference(), item.dueDate(), days, amount));
        }
        documents.sort(Comparator.comparing(AgingDocument::daysOverdue).reversed());
        return new AgingRow(partnerId, name, bucket(buckets, PaymentTermsUtils.AgingBucket.CURRENT),
                bucket(buckets, PaymentTermsUtils.AgingBucket.DAYS_1_30), bucket(buckets, PaymentTermsUtils.AgingBucket.DAYS_31_60),
                bucket(buckets, PaymentTermsUtils.AgingBucket.DAYS_61_PLUS), total, credits, documents);
    }

    private static BigDecimal bucket(Map<PaymentTermsUtils.AgingBucket, BigDecimal> buckets, PaymentTermsUtils.AgingBucket bucket) {
        return buckets.getOrDefault(bucket, Money.ZERO);
    }

    private static boolean isReceipt(Movement m) {
        boolean moneyIn = m.line().getDebit().signum() > 0;
        return moneyIn != (m.journal().getReversesJournalId() != null);
    }

    private SalesReport salesReport(Period period, Map<UUID, List<RoleTotal>> groups, Function<UUID, String> code, Function<UUID, String> name) {
        List<SalesTotal> rows = groups.entrySet().stream()
                .map(e -> salesTotal(e.getKey(), code.apply(e.getKey()), name.apply(e.getKey()), e.getValue()))
                .filter(t -> t.sales().signum() != 0 || t.salesReturns().signum() != 0 || t.cost().signum() != 0)
                .sorted(Comparator.comparing(SalesTotal::grossProfit).reversed()).toList();
        return new SalesReport(period, rows, salesTotal(null, null, null, groups.values().stream().flatMap(List::stream).toList()));
    }

    private static SalesTotal salesTotal(UUID id, String code, String name, List<RoleTotal> totals) {
        BigDecimal sales = roleSum(totals, AccountRole.SALES).negate();
        BigDecimal returns = roleSum(totals, AccountRole.SALES_RETURNS);
        BigDecimal cost = roleSum(totals, AccountRole.COST_OF_GOODS_SOLD);
        BigDecimal net = sales.subtract(returns);
        BigDecimal profit = net.subtract(cost);
        return new SalesTotal(id, code, name, sales, returns, net, cost, profit, net.signum() <= 0 ? null
                : profit.multiply(BigDecimal.valueOf(100)).divide(net, 1, RoundingMode.HALF_UP));
    }

    private static BigDecimal roleSum(List<RoleTotal> totals, AccountRole role) {
        return totals.stream().filter(t -> t.role() == role).map(RoleTotal::net).reduce(Money.ZERO, BigDecimal::add);
    }

    private static Map<UUID, List<RoleTotal>> group(List<RoleTotal> totals) {
        Map<UUID, List<RoleTotal>> result = new HashMap<>();
        totals.forEach(t -> result.computeIfAbsent(t.key(), k -> new ArrayList<>()).add(t));
        return result;
    }

    private List<Movement> fetch(Collection<UUID> accountIds, Period period) {
        List<Movement> movements = lineRepository.movements(accountIds, period.from(), period.to(), Limit.of(MAX_ROWS + 1));
        if (movements.size() > MAX_ROWS) {
            throw new ValidationException("The period has more than " + MAX_ROWS + " entries. Select a shorter period.");
        }
        return movements;
    }

    private AccountingSettings requireStarted() {
        return settingsRepository.findAll().stream().filter(AccountingSettings::isStarted).findFirst()
                .orElseThrow(() -> new BusinessRuleException("The books have not started"));
    }

    static LocalDate financialYearStart(LocalDate date, int startMonth) {
        LocalDate start = LocalDate.of(date.getYear(), startMonth, 1);
        return start.isAfter(date) ? start.minusYears(1) : start;
    }

    private static LocalDate later(LocalDate a, LocalDate b) {
        return a.isAfter(b) ? a : b;
    }

    private Map<UUID, BigDecimal> net(LocalDate from, LocalDate to) {
        return lineRepository.totals(from, to).stream().collect(Collectors.toMap(AccountTotal::accountId, AccountTotal::net));
    }

    private static BigDecimal amount(Map<UUID, BigDecimal> balances, UUID accountId) {
        return balances.getOrDefault(accountId, Money.ZERO);
    }

    private static BigDecimal profit(List<LedgerAccount> accounts, Map<UUID, BigDecimal> balances) {
        return accounts.stream().filter(a -> a.getType() == AccountType.INCOME || a.getType() == AccountType.EXPENSE)
                .map(a -> amount(balances, a.getId())).reduce(Money.ZERO, BigDecimal::add).negate();
    }

    /** Liabilities and equity are shown as positive amounts when they have a credit balance. */
    private static List<AccountAmount> amounts(List<LedgerAccount> accounts, Map<UUID, BigDecimal> balances, AccountType type) {
        return accounts.stream().filter(a -> a.getType() == type && amount(balances, a.getId()).signum() != 0)
                .map(a -> new AccountAmount(a.getId(), a.getCode(), a.getName(),
                        type == AccountType.ASSET ? amount(balances, a.getId()) : amount(balances, a.getId()).negate())).toList();
    }

    private static BigDecimal total(List<AccountAmount> amounts) {
        return amounts.stream().map(AccountAmount::amount).reduce(Money.ZERO, BigDecimal::add);
    }

    private static List<BigDecimal> role(List<LedgerAccount> accounts, List<Map<UUID, BigDecimal>> totals, AccountRole role) {
        UUID id = accounts.stream().filter(a -> a.getRole() == role).findFirst().orElseThrow().getId();
        return totals.stream().map(t -> amount(t, id)).toList();
    }

    private static List<ProfitLine> lines(List<LedgerAccount> accounts, List<Map<UUID, BigDecimal>> totals, Predicate<LedgerAccount> include,
                                          boolean income) {
        return accounts.stream().filter(include)
                .map(a -> new ProfitLine(a.getId(), a.getName(), totals.stream().map(t -> amount(t, a.getId()))
                        .map(v -> income ? v.negate() : v).toList()))
                .filter(l -> l.amounts().stream().anyMatch(v -> v.signum() != 0)).toList();
    }

    private static List<BigDecimal> sum(List<ProfitLine> lines, int periods) {
        return Stream.iterate(0, i -> i < periods, i -> i + 1)
                .map(i -> lines.stream().map(l -> l.amounts().get(i)).reduce(Money.ZERO, BigDecimal::add)).toList();
    }

    private static List<BigDecimal> combine(List<BigDecimal> a, List<BigDecimal> b, BinaryOperator<BigDecimal> operator) {
        List<BigDecimal> result = new ArrayList<>();
        for (int i = 0; i < a.size(); i++) {
            result.add(operator.apply(a.get(i), b.get(i)));
        }
        return result;
    }

    private static List<BigDecimal> negate(List<BigDecimal> amounts) {
        return amounts.stream().map(BigDecimal::negate).toList();
    }
}
