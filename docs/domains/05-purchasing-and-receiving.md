# 05 — Procurement & Inbound Receiving

Gated by `Feature.PURCHASING`. Manages supplier Purchase Orders (POs), automatic price-break resolution, extra charges, and inbound batch/serialized receiving into warehouse stock.

---

## 1. Purchase Order Lifecycle (`PurchaseOrder.Status`)

```mermaid
stateDiagram-v2
    [*] --> PENDING
    PENDING --> PLACED : "Issue / Place PO"
    PENDING --> ON_HOLD : "Hold"
    PENDING --> CANCELLED : "Cancel"
    PLACED --> IN_PROGRESS : "Receive partial"
    PLACED --> COMPLETE : "Receive all lines"
    PLACED --> ON_HOLD : "Hold"
    PLACED --> CANCELLED : "Cancel"
    ON_HOLD --> PLACED : "Resume"
    ON_HOLD --> CANCELLED : "Cancel"
    IN_PROGRESS --> COMPLETE : "All lines received"
    IN_PROGRESS --> ON_HOLD : "Hold"
    IN_PROGRESS --> CANCELLED : "Cancel"
```

---

## 2. Functional Requirements

### 2.1 PO Creation & Line Auto-Pricing
- References are generated from the tenant's `PO` `ReferenceSequence`.
- `PurchaseOrderLineItem` links to a `SupplierPart` (and target `Part`).
- When `unitPrice` is omitted, the service resolves the best matching `SupplierPriceBreak` for the line quantity and converts currency if needed (`MULTI_CURRENCY`).
- `PurchaseOrderExtraLine` captures shipping, customs, or tooling fees.
- Issuing a PO (`PENDING -> PLACED`) increments `PartStockSummary.onOrder` by `quantity * packQuantity`.

### 2.2 Inbound Receiving
- Receiving a line item (`POST /api/v1/purchase-orders/{id}/receive`) converts received supplier packs into internal base units (`receivedQty * supplierPart.packQuantity`).
- Supports **batch** receiving (single `StockItem` with optional `batchCode` & `expiryDate`) and **serialized** receiving (`Feature.SERIAL_TRACKING`, creating one `quantity = 1` `StockItem` per serial number).
- Decrements `PartStockSummary.onOrder` and increments `inStock`.
- Transitions `PLACED -> IN_PROGRESS`, and automatically transitions to `COMPLETE` (setting `completeDate`) once all line items reach full received quantity.
- Generates printable PO HTML/PDF documents via `PurchaseOrderReportDataProvider`.

### 2.3 Payment Terms & Due Date
- `NET_15`, `NET_30`, and `NET_60` count from the latest receipt. The due date is empty until the first receipt, and each later receipt moves it.
- `POST /api/v1/purchase-orders/{id}/receive` accepts an optional `receivedDate` (default: today), which is stored as `lastDeliveryDate`.
- `DUE_ON_RECEIPT` is due on the date on which the order is placed, and `CUSTOM` requires a due date. Neither changes when items are received. A due date that is sent together with `NET` terms also stays fixed.
- Orders that were placed before migration `V41` keep their due dates until their terms are edited. Pending orders with `NET` terms follow the delivery rule.

### 2.4 Walk-in Purchases (`Feature.WALK_IN`)
- `POST /api/v1/purchase-orders` accepts either `supplierId` or `guestName` with an optional `guestPhone`. A walk-in purchase refers to one shared supplier per tenant (`Company.walkInSupplier`), and the seller is stored on the order. With `saveAsSupplier`, the seller becomes a supplier and the order is an ordinary order. This requires `COMPANY:CREATE`.
- A line on a walk-in purchase names the catalog item in `partId`, and `unitPrice` is required. The service finds or creates the `SupplierPart` of the shared supplier with a pack quantity of 1. These supplier parts are excluded from the supplier list of the item, price comparisons, and purchase suggestions.
- The order is always due on receipt and must be paid in full before items are received (`WALK_IN_MUST_PAY_IN_FULL`). Supplier credit notes cannot be used as payment.
- A supplier return requires the original order. It is settled by a refund or an offset against that order, but not by a supplier credit note.

---

## 3. Business Invariants
- Target company must have `Company.supplier == true`.
- Receiving is permitted only when PO status is `PLACED` or `IN_PROGRESS`.
- Cancelling a `PLACED` or `IN_PROGRESS` PO releases remaining unreceived `onOrder` summary quantities.
- `COMPLETE` and `CANCELLED` are terminal states.
