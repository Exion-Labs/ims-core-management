package com.ims.accounting.domain.model;

import static com.ims.accounting.domain.model.AccountType.ASSET;
import static com.ims.accounting.domain.model.AccountType.EQUITY;
import static com.ims.accounting.domain.model.AccountType.EXPENSE;
import static com.ims.accounting.domain.model.AccountType.INCOME;
import static com.ims.accounting.domain.model.AccountType.LIABILITY;

/** Accounts that posting rules refer to. Each tenant has exactly one account for each role. */
public enum AccountRole {
    CHECKS_NOT_CLEARED("1100", "Checks not yet cleared", ASSET),
    ACCOUNTS_RECEIVABLE("1200", "Accounts receivable", ASSET),
    INVENTORY("1300", "Inventory", ASSET),
    SUPPLIER_ADVANCES("1400", "Supplier advances", ASSET),
    SUPPLIER_CREDIT("1410", "Supplier credit", ASSET),
    EQUIPMENT("1500", "Equipment", ASSET),
    ACCOUNTS_PAYABLE("2100", "Accounts payable", LIABILITY),
    CUSTOMER_ADVANCES("2200", "Customer advances", LIABILITY),
    CUSTOMER_CREDIT("2210", "Customer credit", LIABILITY),
    LOANS("2500", "Loans", LIABILITY),
    OPENING_EQUITY("3000", "Opening equity", EQUITY),
    OWNER_CAPITAL("3100", "Owner capital", EQUITY),
    OWNER_DRAWINGS("3200", "Owner drawings", EQUITY),
    SALES("4000", "Sales", INCOME),
    SALES_RETURNS("4100", "Sales returns", INCOME),
    OTHER_INCOME("4900", "Other income", INCOME),
    COST_OF_GOODS_SOLD("5000", "Cost of goods sold", EXPENSE),
    PURCHASE_COSTS("5100", "Purchase costs", EXPENSE),
    INVENTORY_LOSSES("5200", "Inventory losses", EXPENSE),
    STOCK_COST_CORRECTIONS("5300", "Stock cost corrections", EXPENSE),
    INTEREST_EXPENSE("6900", "Interest expense", EXPENSE);

    private final String code;
    private final String accountName;
    private final AccountType type;

    AccountRole(String code, String accountName, AccountType type) {
        this.code = code;
        this.accountName = accountName;
        this.type = type;
    }

    public String code() { return code; }
    public String accountName() { return accountName; }
    public AccountType type() { return type; }
}
