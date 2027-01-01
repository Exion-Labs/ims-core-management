# 07 — Fulfillment, Returns & Transfers

Covers outbound customer fulfillment (`Feature.SALES`), customer Return Merchandise Authorizations (`Feature.RETURNS`), and two-stage inter-warehouse stock movements (`Feature.TRANSFERS`).

---

## 1. Order Lifecycles

### 1.1 Sales Order (`SalesOrder.status`)
```mermaid
stateDiagram-v2
    [*] --> PENDING
    PENDING --> IN_PROGRESS : "Allocate / Create Shipment"
    PENDING --> CANCELLED : "Cancel"
    IN_PROGRESS --> SHIPPED : "All lines shipped"
    IN_PROGRESS --> CANCELLED : "Cancel (releases allocations)"
```

### 1.2 Transfer Order (`TransferOrder.status`)
```mermaid
stateDiagram-v2
    [*] --> PENDING
    PENDING --> IN_TRANSIT : "Dispatch from Source"
    PENDING --> CANCELLED : "Cancel"
    IN_TRANSIT --> COMPLETE : "Receive at Destination"
    IN_TRANSIT --> CANCELLED : "Cancel (restores OK at Source)"
```

---

## 2. Functional Requirements

### 2.1 Sales Orders & Shipments (`SalesOrder`, `SalesOrderShipment`, `SalesOrderAllocation`)
- References generated via `SO` `ReferenceSequence`; customer must have `Company.customer == true`.
- Stock is reserved via `SalesOrderAllocation` (incrementing `PartStockSummary.allocatedToSales`) and grouped into `SalesOrderShipment`s.
- **Dispatch & Partial Lot Split**: Shipping a `SalesOrderShipment` deducts stock (auto-splitting a batch `StockItem` if only part of the lot is allocated), assigns `customerId` on shipped serialized/split items, releases `allocatedToSales`, and generates Packing List PDFs.

- **Credit Days**: `NET_15`, `NET_30`, and `NET_60` count from the latest shipment or service delivery (`lastDeliveryDate`). The due date is empty until then. Undoing a service delivery restores the previous date. A due date that is sent together with `NET` terms stays fixed. Orders created before migration `V41` keep their due dates until their terms are edited.
- **Credit Limit**: The amount used is the unpaid balance of all issued orders, including the current order, less the available customer credit. It is compared with `Company.creditLimit` in the currency of the customer. Drafts are excluded, a customer without a limit is not checked, and a limit of zero permits no credit.
- The check runs when an order is issued, when the total of an issued order increases, when a shipment is completed, and when services are delivered. Appointment checkout runs it once, after recording the payments. The customer record is locked during the check.
- Above the limit, the API returns status 422 with the code `CREDIT_LIMIT_EXCEEDED` and the amounts in `details`. A user with `ORDER:CREDIT_APPROVE` can call `POST /api/v1/sales-orders/{id}/credit-approval` with a reason. The approval covers that order up to the approved amount and is recorded in the audit log. Credit Hold cannot be approved in this way.
- **Walk-in Orders** (`Feature.WALK_IN`): `POST /api/v1/sales-orders` accepts either `customerId` or `guestName` with an optional `guestPhone`. A walk-in order refers to one shared customer per tenant (`Company.walkIn`), and the guest is stored on the order. With `saveAsCustomer`, the guest becomes a customer and the order is an ordinary order. This requires `COMPANY:CREATE`.
- A walk-in order is always due on receipt and accepts only cash, card, bank transfer, check, or other payments. A shipment or service delivery with an open balance is rejected with status 422 and the code `WALK_IN_MUST_PAY_IN_FULL`. Appointment checkout therefore records payments before it ships goods or delivers services.
- The shared customer cannot be edited or deleted, and it has no statement and no lump-sum receipts. The feature is checked only when a walk-in order is created, so open orders can be completed after it is turned off.

### 2.2 Return Orders (`ReturnOrder` — RMA)
- Gated by `Feature.RETURNS` (requires `Feature.SALES`).
- Linked to a `customer` (and optionally original `SalesOrder`). A walk-in return requires the original order and accepts only its items. It cannot be settled as store credit, and a replacement order receives the name and phone number of the guest.
- **Disposition**: Upon receipt, each `ReturnOrderLineItem` is dispositioned into warehouse stock with status `OK` (restocked), `QUARANTINED`, `DAMAGED`, or `REJECTED` (clearing `customerId` and updating `PartStockSummary`).

### 2.3 Two-Stage Warehouse Transfers (`TransferOrder`)
- Gated by `Feature.TRANSFERS`.
- **Stage 1 (Dispatch)**: Moves allocated `StockItem`s out of source availability by setting `status = IN_TRANSIT` so they cannot be double-allocated while on a truck.
- **Stage 2 (Receive)**: Moves items into `destinationLocationId` (non-structural) and restores `status = OK`, recording `StockItemTracking` entries at both stages.

---

## 3. Business Invariants
- `SalesOrder` cannot be shipped with unallocated/insufficient stock.
- `TransferOrder` `sourceLocationId` and `destinationLocationId` must be valid, non-structural locations.
- Cancelling an `IN_PROGRESS` `SalesOrder` releases all open `SalesOrderAllocation`s.
