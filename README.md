# zdroid-api

The new REST backend for ZDroid. It is built with Java 25 and Spring Boot 4.2.

It runs **alongside** the legacy `service/zdroid.aspx`. Both talk to the same BMS ERP database (SQL Server). The legacy app and service are not changed.

## Design rules

- **Wrap the ERP. Don't rewrite it.**
  - Business logic stays in the ERP's stored procedures, functions and views.
  - Data access uses Spring `JdbcClient` with bound parameters only.
  - There is no JPA and no string-built SQL.
- **The server decides the user's scope.**
  - Company, branch, sales units (SBE) and warehouses come from the user's `BMS_USER_TERM_PARAMS`, through `UserScopeService`.
  - The server never takes them from request parameters.
- **Stateless JWT authentication.**
  - Users sign in with their BMS credentials and get a 15-minute access token and a 30-day refresh token.
  - A refresh succeeds only while the user still has `TERMINAL_FLAG=1` and `INACTIVE_FLAG=0`.
  - Refresh tokens are stateless, so this milestone adds **no tables** to the ERP database.
- **Errors follow RFC 9457.**
  - Every error is a problem response with a stable `code` and a `requestId`.
  - SQL text and stack traces never reach the client.
- **App versions are checked through a header.**
  - Clients send `X-App-Version`.
  - If the version is below `zdroid.app.min-version`, the server returns `426`.

## Endpoints

### Sales levels while writing a document

`POST /sales-levels` `{itemCodes}` (up to 500) answers, per item and in the same order, `{itemCode, unitCost, low, high, atLow}`: what the app needs to tell which level the sales ratio report ("Satış əmsal hesabatı") would give the item at any price. The app asks once per item and calculates the rest itself. It changes nothing. Users without sales units get 403 `no_sales_units`.

- **Ratio** = discounted price (plus 18% for `V18`, which the ERP adds on top) ÷ the item's `M03` price ("Maya dəyəri (0)"). Not `M01`, which M% uses: the published November 2026 rows give whole quantities with `M03` and not with `M01`.
- **Class.** Dəftərxana and Porselen are not in the ERP. `sales-levels/item-classes.txt` assigns them to the item groups by name (`INV_GROUP.INV_GROUP_DESC`). Items of the producers Alınma, Alınma (Təchizat) and Alınma (Yeməkxana) have their own limit instead, and so do groups missing from the file (not in use; decided 2026-12-22).
- **Limits:** `sales-levels/sales-ratios.json`, in the format the report's settings page exports. The limits themselves are Çeşid (`ASSORTMENT`); below is Qeyri Çeşid (`NON_ASSORTMENT`), above is Brend (`BRAND`). `atLow` is the level exactly at `low`. Alınma has one limit (`high` is null): Çeşid from it up, never Brend. Exactly at it is `purchase.equal`, set to `assortment` for now (2026-12-22); the report's own default leaves it open.
- **No level** (`low` null): Qardaşlar items, which the report leaves out, and unknown items. `atLow` null: not decided. An item without a cost (`unitCost` null or 0) is `NON_ASSORTMENT`, as in the report.
- **Offline use** was considered and put off: see "Option: sales levels offline" in the app's README.
- **Changing them without a build:** `ZDROID_SALES_RATIOS_FILE` and `ZDROID_ITEM_CLASSES_FILE` (such as `file:C:/zdroid/sales-ratios.json`), then restart. A file that cannot be used stops the API from starting. `ZDROID_SALES_LEVEL_COST` changes the cost price list.

### Milestone 10: remaining writes

With this milestone, every legacy action the app calls has a new endpoint, except `cancelIro` (never ported, by decision).

| Endpoint | Legacy action | Who may (legacy rule in brackets) |
|---|---|---|
| `PUT /customers/{code}/location` `{latitude, longitude}` | `addLocation` | Customer assigned to the user's sales units [anyone, any customer] |
| `PUT /customers/{code}/accounts/{salesUnit}/credit-limit` `{amount}` | `updateCreditLimit` | Credit-limit editors, company-wide [same hard-coded list] |
| `PUT /customers/{code}/accounts/{salesUnit}/sale-target` `{amount}` | `updateSaleTarget` | Branch managers, own customer and unit [no check; the app showed the button to branch managers] |
| `PUT /customers/{code}/accounts/{salesUnit}/payment-target` `{amount}` | `updatePaymentTarget` | Same as sale target |
| `GET/POST/DELETE /refused-orders/{trxNo}/lock`, `POST /refused-orders/{trxNo}/cancel` | `cancelSaleOrder` | See below [anyone, any order] |
| `POST /invoices/{trxNo}/e-invoice-request` | `copyToVhf` | Invoice of a customer assigned to the user's units [anyone, any invoice] |
| `PUT /label-print-list` `[{barcode, quantity}]` | `sendBarcodePrintInfo` | The caller's own list |

Notes:
- **Location.** As in legacy, saving a location also runs `SP_RESTORE_CREDIT_LIMIT`, which puts back credit limits held in `SBE_BP_BAK`. That is why the customer must be one of the user's. A (0, 0) location is refused; the legacy app checked that itself. Coordinates may have any number of decimals (a phone reports a double, such as 40.40931234567891) and are kept to seven, about a centimetre; the ERP stores them as text.
- **Credit limit and targets** need the customer–unit link to exist in `SBE_BP`, otherwise 404 `account_not_found`. Legacy's procedures silently updated nothing.
- **Refused-order cancel:**
  - The order must be one the user sees in the order-status screen. That is the `SP_BP_OPEN_DOCS` rule: its sales unit is in the user's hierarchy, or its warehouse is the user's `PARAM_WHS`. Otherwise 404.
  - It must still be open (409 `order_closed`), and the ERP must show it as refused or cancelled in picking (`FN_GET_DOC_PICK_STATUS` = 'C'; otherwise 409 `order_not_refused`). Legacy checked that last rule only in the app.
  - The user must hold the order's lock, as the legacy screen took it on opening.
  - The cancel itself is the same SQL as the approval-screen cancel (`SP_CLOSE_ORDER` with status 5, plus `APPROVAL_TRX`), but with the user's company instead of a hard-coded `'1000'`.
  - The order is shown with `GET /reports/documents/{trxNo}`.
  - `GET /reports/customers/{code}/open-orders` marks such orders with `refused: true`. `SP_BP_OPEN_DOCS` returns only the pick status's description, so the API compares it with the `INV_PICK_STATUS` description for `C`. Legacy compared the text "Ləğv/İmtina edilib" in the app.
- **E-invoice request:**
  - `SP_SIN_TO_VHF` runs its own named transaction and swallows every error without a message. So the API calls it outside any transaction, checks the invoice first (bank-paid, untaxed: 409 `not_eligible`), and reads the result from the database afterwards (the type-78 request with `DOC_NO` = invoice).
  - **No duplicates.** An open request for the same invoice is returned instead of a second one being made (`created: false`). A per-invoice lock covers double taps. Legacy made a new request on every tap.
- **Labels.** Each upload replaces the user's list in `INV_BC_LABELS` / `INV_BARCODE_USER`, so repeating it is harmless. Unknown barcodes are skipped and listed in `unknownBarcodes`, and the rest are kept, as in legacy. Repeated barcodes are added up.
- **Repeating requests.** All of these are safe to repeat (replacements, or a cancel that then answers 409), so none needs an `Idempotency-Key`.
- **Not ported:** `closeOrder` (the order's "Qaiməyə" button). The legacy app never shows it.

### Milestone 9: reports

The read-only reports of the legacy "Hesabatlar" menu and customer screens, as JSON. Legacy returned some of them as HTML, and the app now lays them out itself. All are `GET` except the price check.

**Who sees what.** Legacy took the sales unit, customer, warehouse and document number from the app and checked none of them, so any signed-in user could read any unit's figures. Now:
- **`salesUnit` is optional.** When given, it must be in the user's hierarchy (403 `sales_unit_not_allowed`). When left out, the user's whole hierarchy is used. The legacy "0 = all units" is gone.
- **Single-unit reports.** Turnover and turnover by brand use ERP functions that take one unit. A user with several roots must choose one (400 `sales_unit_required`, which lists the choices).
- **Users with no sales units get 403 `no_sales_units`.** Passing an empty list to `FN_GET_SBE_HIERARCHY_FROM_LIST` would return every unit.
- **Customer reports** need the customer to be assigned to one of the user's units (403 `customer_not_allowed`).
- **Documents.** A document is shown if its sales unit is in the user's hierarchy or its warehouse is one of the user's. Otherwise the API returns 404, so document numbers cannot be probed.
- **Stock movement** is only for the user's warehouses: `PARAM_WHS`, `PARAM_OWHS` and `PARAM_WHS_LIST` (403 `warehouse_not_allowed`).
- **Periods** are inclusive dates, at most 366 days.
- **Amounts** are numbers, not culture-formatted strings.

| Endpoint | Legacy action | Notes |
|---|---|---|
| `GET /reports` | `getMenuItems` | The reports this user may open. Order approvers also get approvals, exchange items and "Müqayisəli artım faizi" (`comparative-growth`, legacy menu 515): a web report whose `url` the app opens in the browser, from `ZDROID_COMPARATIVE_REPORT_URL` (default: legacy's address; empty hides it). Credit-limit editors (`zdroid.permissions.credit-limit-editors`, default the legacy list plus S027) get credit limits. `/me` lists the new `credit-limit-editor` permission. |
| `GET /reports/sales-ratio` | (new) | "Satış əmsal hesabatı": a web report published elsewhere (`ZDROID_SALES_RATIO_REPORT_URL`; empty hides it), served as an HTML page with only the rows of the caller's sales units (the whole hierarchy). The page is unchanged; only its embedded data blocks are rewritten: the unit structure, the sales rows (inlined instead of the data files the page would fetch with every unit's rows), the payments with their monthly total recomputed, and the company-wide audit figures (emptied). The published data is read at most once per `ZDROID_SALES_RATIO_CACHE` (default 30m); if it cannot be read, the last copy is served. 403 `not_in_report` when none of the caller's units is in it; 502 `report_format_changed` if the page's layout changed (never served unfiltered), 502 `report_unavailable` if it cannot be read. Listed in `GET /reports` for users with sales units. |
| `GET /reports/sales-ratio/products/{code}` | (new) | One unit's product details, which the page loads when a brand is opened. Only the caller's units (403 `sales_unit_not_allowed`). |
| `GET /reports/sales-unit-turnover` | `sbeturnover` | Per unit: cash, bank, sales, discount, the ERP's profit, and sales per item category; plus totals. Legacy's app took cash and profit from the first category row only; the API adds up all rows. |
| `GET /reports/sales-unit-turnover/by-brand` | `sbeturnoverextended` | |
| `GET /reports/sales-targets/monthly?year&month` | `getSbeTargetReport` | |
| `GET /reports/sales-targets/yearly?year` | `getSingleSbeTargetReport` | |
| `GET /reports/deleted-picks` | `getDeletedInvPickReport` | |
| `GET /reports/customer-balances` | `bpbalance` | Legacy's `"0"` path was a SQL syntax error, so it never worked. |
| `GET /reports/order-status` | `bporderstatus` | Legacy's join repeated warehouse rows once per unit in the hierarchy. Now each row appears once, and the line count `A` is included. |
| `GET /reports/delivery-status` | `sbeDelivers` | |
| `GET /reports/exchange-items` | `getBpInvExchReport` | Order approvers only. Legacy hid it in the menu but did not check on the server. |
| `GET /reports/customers/{code}/account` | `bpTurnoverData` | One row per sales unit, plus `canEditCreditLimit`. Legacy matched with `LIKE '%x%'` and returned an arbitrary first row. |
| `GET /reports/customers/{code}/transactions?item&type=17&type=19` | `getBpTrxList` | Includes the running balance. As in legacy, it also shows the customer's transactions under units no longer linked to them (former reps). |
| `GET /reports/customer-transactions?item&type=17` | `getBpTrxList` without `bpcode` | Every customer of the user's units, as legacy's report did with no customer chosen. An item (code or part of a name) or a type is required (400 `filter_required`), as legacy required. No `archive`: legacy's flag switched the whole service to an archive SQL Server, which the API has no connection to. |
| `GET /reports/customers/{code}/category-sales` | `bpCategorySale` | |
| `GET /reports/customers/{code}/item-sales` | `getsalesactivity` | Was HTML. |
| `GET /reports/customers/{code}/open-credit-memo-requests` | `bpOpenCreditMemoRequests` | Was HTML. |
| `GET /reports/customers/{code}/open-orders` | `bpOpenDocs` | `SP_BP_OPEN_DOCS` limits rows by the signed-in user. |
| `GET /reports/customers/{code}/deliveries` | `bpDelivers` | `SP_BP_DELIVERS` limits rows by the signed-in user. |
| `GET /reports/documents/{trxNo}` | `getdoc`, `getDocForPrint`, `getDoc`, `getOrderForStatsByNo` | Header, lines (with barcode and brand) and the legacy footer totals. Covers SRQ, SOR, SIN, SCM and DLV. The customer and sales unit come from the header, or when it has none from the customer transaction (BP_TRX, OBP_TRX, RBP_TRX), as legacy read them; the warehouse from the header or the first line, with its name (`warehouseName`). Invoices copied from a delivery leave all three empty in the header, so the visibility check had nothing to go on and answered 404. The app prints from this, which also fixes the legacy receipt print: it never printed, because `getDoc` sent no document number or total. |
| `GET /customers/{code}/returnable-sales?item&quantity` | `getTrxForReturn` | |
| `GET /customers/locations` | `getCustomerLocation` | All the user's customers in one call. Legacy made one call per list row. |
| `GET /customers/{code}/location` | `getCustomerLocation` | |
| `GET /reports/stock-movement?item&warehouse` | `invMvmnt` | Was HTML. The default warehouse is `PARAM_WHS`. |
| `POST /price-checks` `{barcode, price}` | `checkPrice` | `SP_CHECK_PRICE` logs the check in `PRICE_CHECK`, so this is a POST. The price code is the user's `PARAM_PRICE_CODE`, not one sent by the app. Store users (`RET…`) only; the procedure itself refuses others. |

**Not ported.** These actions are never called by the legacy app: `bptrxreport`, `bpordersreport`, `getBpBalance` and `getdocxml`. Their data is covered above.

**The cancel button in the order-status flow** (`cancelSaleOrder`) is a write, so it is in milestone 10.

### Milestone 8: server-side discount check

For van sales (`SALE` / `SALE_OVER_DISCOUNT`) **the server decides which of the two a document is**, whatever the device sent. Legacy let the device decide.

The rule is the legacy one, using the same data the device's catalog came from (`SP_TRANSFORM_PRICE_LIST_ALL`):
- **Price code:** the customer's general price code from `BP_PRICE`.
- **Allowed net price per item:** the highest `PRICE_LIST.PRICE` for that code, less the highest `MAX_DISCOUNT_RATIO` for it.
- **When a line needs approval:** its net price (price × (100 − discount) / 100) is below the allowed net price by more than rounding (0.00005).
  - Comparing net prices, not just the discount field, also catches a lowered price sent with 0% discount.
  - A stale catalog can only push a sale towards approval, never past it.
- **Items with no list price for the customer's code also need approval.** The legacy catalog never offered such items.
- **One such line makes the whole document `SALE_OVER_DISCOUNT`.** The ERP then creates it as an order awaiting approval (`SP_CREATE_ORDER_DOC`), as before.
- **The response returns `type` as created, plus `overDiscountItems`,** so the app can tell the user why.

**The unit cost (`TERMINAL_REQ.UNIT_COST`) is now taken from the `M01` price** ("Maya dəyəri") for every document type, which is what the legacy device sent from its catalog. The request no longer has a `unitCost` field. An old client that still sends it is ignored.

**Orders and returns are not reclassified.** Legacy only checked discounts in sales mode.

### Milestone 7: transfer workflows

A transfer between warehouses goes through these stages in the ERP: **request** (ITR, `RINV_DOC` type 53) → **order** (IRO, `OINV_DOC` type 41, needs approval) → **shipment** out of the source (ITO, `INV_DOC` type 6) → **receipt** into the target (ITI, created by the ERP from the shipment).

**Transfer order approval** (the transfer tab of "Təsdiqləmələr"), order approvers only. The rules are the same as for sale orders: the order's lock, an order still awaiting approval, refusal to delete the last line, and one transaction per change.

| Method and path | Replaces legacy action |
|---|---|
| `GET /api/v1/transfer-orders/awaiting-approval` | `getTransferOrdersToConfirm` |
| `GET /api/v1/transfer-orders/{trxNo}` | `getTransferOut` with type 41 |
| `PUT` / `DELETE /api/v1/transfer-orders/{trxNo}/lines/{lineId}` | `updateInvInTransferOrder`, `deleteInvFromTransferOrder` |
| `POST /api/v1/transfer-orders/{trxNo}/approve` | `confirmTransferOrder` |
| `POST /api/v1/transfer-orders/{trxNo}/cancel` | `cancelTransferOrder` |
| `GET` / `POST` / `DELETE /api/v1/transfer-orders/{trxNo}/lock` | the lock actions |

**Transfer status** ("Transfer Statistikası"), for the user's own warehouse:

| Method and path | Replaces legacy action | Allowed for |
|---|---|---|
| `GET /api/v1/transfers` | `getTransferStatus` | Incoming shipments, plus orders and requests in or out. Each row has `stage`, `direction` (IN/OUT), picking counts for orders and the loading status for shipments. |
| `GET /api/v1/transfers/{trxNo}` | `getTransferOut` | Any transfer from or to my warehouse |
| `PUT /api/v1/transfers/{trxNo}/lines/{lineId}/picked` | `updateInvInTransferOut` | Receiving warehouse of an open shipment; at most the shipped quantity |
| `POST /api/v1/transfers/{trxNo}/receive` | `copyToIti` | Receiving warehouse of an open shipment |
| `POST /api/v1/transfers/{trxNo}/convert-to-order` | `copyToIro` | Supplying warehouse of an open request |
| `POST /api/v1/transfers/{trxNo}/ship` | `copyToIto` | Supplying warehouse of an approved order |
| `GET` / `POST` / `DELETE /api/v1/transfers/{trxNo}/lock` | the lock actions | Same as viewing |

**Differences from legacy**
- **Company and warehouse come from the user's settings**, not from the app.
- **Each step is limited to the side of the transfer the legacy app offered it to** (see the table). Legacy's server let anyone run any step on any document number.
- **Receive, convert and ship need an own warehouse** that differs from the order warehouse. This is the legacy app's `isHotSale` rule, now checked on the server.
- **Every step needs the document's lock and an open document.** A message from the `SP_COPY_TO_*` procedures is shown to the user and the transaction is rolled back. Legacy showed it as plain text and closed the screen either way.
- **Shipment locks get the real form id.** Legacy sent 0, because its status query never returned the id.
- **Lines come once, with a list of barcodes.** Legacy repeated a line once per barcode and dropped items without one.
- **Requests are limited to type 53** (the only type the detail screen could open), and the status list no longer repeats rows for documents with several shipping records or lock rows.

**Not ported: `cancelIro`.** The legacy app's "cancel" button on approved orders calls an action the current service does not have. It probably worked once and was removed on the server, while the button stayed in the app. The new app has no such step; if it is wanted again, it needs a decision on who may cancel an approved order.

### Milestone 6: order approval, open requests and document locks

**Sale order approval** (legacy "Təsdiqləmələr" screen), order approvers only:

| Method and path | Replaces legacy action |
|---|---|
| `GET /api/v1/sale-orders/awaiting-approval` | `getSaleOrdersToConfirm` |
| `GET /api/v1/sale-orders/{trxNo}` | `getSaleTrxForConfirm` (now with the order header) |
| `PUT /api/v1/sale-orders/{trxNo}/lines/{lineId}` | `updateInvInSaleOrder` |
| `DELETE /api/v1/sale-orders/{trxNo}/lines/{lineId}` | `deleteInvFromSaleOrder` |
| `POST /api/v1/sale-orders/{trxNo}/approve` | `confirmSaleOrder` |
| `POST /api/v1/sale-orders/{trxNo}/cancel` | `cancelSaleOrder` |

**Open sale requests** (legacy "Sorğu Statistikası" screen):

| Method and path | Replaces legacy action | Who |
|---|---|---|
| `GET /api/v1/sale-requests/open` | `openRequests` | Requests of my warehouse and sales units |
| `GET /api/v1/sale-requests/{trxNo}` | `getOrderForStatsByNo` for SRQ | Same |
| `POST /api/v1/sale-requests/{trxNo}/lines` | `insertInvIntoSaleRequest` ("Mallar", never sent by legacy, see below) | Same |
| `PUT` / `DELETE /api/v1/sale-requests/{trxNo}/lines/{lineId}` | `updateInvInSaleRequest`, `deleteInvFromSaleRequest` | Same |
| `POST /api/v1/sale-requests/{trxNo}/cancel` | `cancelRequest` | Branch managers |
| `POST /api/v1/sale-requests/{trxNo}/convert-to-order` | `copyToSor` | Branch managers |

**Locks:** `GET`, `POST` and `DELETE` on `/{trxNo}/lock` of either resource replace `getDocumentLockInfo`, `lockDocument` and `unlockDocument`. The app locks when it opens a document and unlocks when it leaves it, as before.

**Permissions, now checked by the server**
- **Order approver:** listed in `zdroid.permissions.order-approvers` (env `ZDROID_ORDER_APPROVERS`, comma-separated). The default is the six users the legacy service hard-coded for the menu. Legacy only hid the menu; anyone could call approve.
- **Branch manager:** the user's ERP setting `PARAM_BRANCH_MANAGER = 1`, which the legacy app read to show the cancel and convert buttons. Legacy didn't check it on the server.
- `GET /me` now returns `permissions` (`order-approver`, `branch-manager`) so the app can show the right screens.

**Locks: differences from legacy**
- Taking a lock is one atomic step, so two users can no longer both get it. Re-locking one's own document adds no duplicate row.
- Every change (lines, approve, cancel, convert) needs the caller to hold the lock (`409 lock_required` / `409 document_locked`, with who has it and since when).
- The form id written to `BMS_FORM_LOCKS` comes from the server: `BMS_FORM` for type 3 for orders, and `3030` for requests as legacy did.
- **Locks still never expire.** The desktop ERP shares the table, and taking over someone else's lock would let two people edit at once. A forgotten lock is cleared by its owner opening and closing the document again, or in the ERP.

**Other differences from legacy**
- Every change requires the document to still be awaiting approval (orders) or open (requests). Legacy could approve an already cancelled order.
- Each change runs in one transaction. The legacy approval wrote two statements without one, and a zero-amount order failed between them.
- Deleting the **last** line is refused (`409 last_line`); cancel the document instead. Legacy left an empty document with its old total.
- Request lines already copied into an order can't be changed or deleted.
- Lines and totals come back from the server after each change. Legacy showed the device's own edited copy, and the app treated most errors as success.
- The order line query no longer hides items without a P01 price.
- The remaining credit limit of a request's customer is joined correctly; legacy showed 0 when the customer had no balance row. It is `null` when no limit is set.
- The item of a line is taken from the stored line, not from the device.
- `APPROVAL_TRX.APPROVE_USER_ID` is also set when an order is cancelled.

**Adding items to a request ("Mallar").** Legacy's request screen had this button. A reversed check in the app (`if (isEmpty(trxNo))` where `!isEmpty` was meant) meant it never sent anything, though the service action and `SP_INSERT_INV_INTO_SALE_REQUEST` are complete. The endpoint takes the item, quantity and discount, and runs the same procedure under the request's lock. It differs from what legacy would have done:
- **Price.** REQ_DOC has no price list; each line keeps the one it was priced from (`RINV_TRX.PRICE_CODE`), and on BMSB1_T a request's lines never differ. The server prices the new line from that price list (else the customer's general one from `BP_PRICE`; `422 no_price_code` if neither exists), using the undiscounted price, and the procedure applies the discount. Legacy would have sent the device's already-discounted price, so the discount would have been applied twice. The line also gets that `PRICE_CODE` and `LIST_PRICE`, which the procedure leaves empty, in the same transaction.
- **An item the request already has** is refused (`409 item_on_request`); the procedure would skip it silently while the service said "OK". This counts lines already copied into an order too, as the procedure does.
- An item without a price in that list gets `422 no_price`, an unknown item `404 item_not_found`.
- The discount is capped at 99.999 and the quantity below 10 million, the procedure's parameter types (`DECIMAL(5,3)`, `DECIMAL(10,3)`). As for line changes, the maximum discount is not checked.
- The procedure's tax is 18% when the request's tax code is `V18`, else 0. That is the ERP's own rule and is kept.

**Not ported, because the legacy app can't call it:** `closeOrder` (its button is never shown).

### Milestone 5: stock counts and warehouse transfers

| Method and path | Replaces legacy action | Notes |
|---|---|---|
| `GET /api/v1/stock-counts?from=&to=&search=&page=&size=` | `getInventorizations` | Counts assigned to me, not started or in progress. Blind and normal together, with a `blind` flag. |
| `GET /api/v1/stock-counts/{trxNo}` | `getInventorization` | The count and its lines. For a blind count, `expectedQuantity` is left out. |
| `POST /api/v1/stock-counts/{trxNo}/start` | `fiziki_inventarlasma_change_status` ("wait") | Sets `PICK_STATUS` N → I. Repeating is harmless. |
| `POST /api/v1/stock-counts/{trxNo}/release` | `fiziki_inventarlasma_change_status` ("reverse") | Sets `PICK_STATUS` I → N. |
| `PUT /api/v1/stock-counts/{trxNo}/result` | `uploadInventorizations` | One count per request. Replaces an earlier upload of the same count, so it is safe to repeat and needs no `Idempotency-Key`. |
| `POST /api/v1/warehouse-transfers` | `sendWhsTransfer` + `commitWhsTransfer` | One warehouse pair per request. Needs an `Idempotency-Key`. |
| `GET /api/v1/warehouse-transfers/amount-limit` | `getWhsAmountInfo` | Value limit of my warehouse and how much is still free, as numbers. |

The other stock reads used by the transfer screens already exist from milestone 2: `getWhsList` is `/warehouses`, `getWhsListQuantity` is `/items/{code}/stock`, and `getWhsInvListQuantity` is `/stock?warehouse=`. The legacy `getInvQtyByWhs` always failed (it read a column named `INV_NAME` that its query never returned), so `/stock?warehouse=` replaces it.

**Stock counts: differences from legacy**
- **One count per upload, in one transaction, under a lock on the count.** Legacy took all counts in one request but deleted only the first count's earlier rows, so re-uploading several counts duplicated rows. It also answered "OK" after an error.
- **Company, branch, warehouse and the blind flag come from the count document** in `WHS_DOC`, not from the device.
- **Only the user's own counts**, still open in the ERP. A closed count can't be started, released or uploaded (`409 stock_count_closed`). Legacy allowed changing the status of any count number of that user from any status.
- **Blind counts hide the expected quantities on the server.** Legacy sent them and relied on the app.
- The list also returns counts already in progress, so a reinstalled device can pick them up again. Search matches anywhere in the number, description or warehouse; legacy needed the exact text or the user's own `%`.

**Warehouse transfers: differences from legacy**
- One side of the transfer must be the user's own warehouse (`PARAM_WHS`), which the legacy screen always did but the service never checked. The other side must be active and not excluded (`07`).
- Staging and the ERP procedure run in one transaction; legacy made two separate calls, and a failure between them left staged rows behind.
- Like legacy, this user's unprocessed rows (`STATUS = 0`) are deleted before staging.
- Each item may appear once per transfer.

### Milestone 4: payments

| Method and path | Replaces legacy action | Notes |
|---|---|---|
| `POST /api/v1/payments` | `sendInvoicePayments`, `sendDepositPayments` | One payment from one customer per request. Needs an `Idempotency-Key`. |
| `GET /api/v1/payments/summary?from=&to=` | `getPaymentInfo` | My collections per customer, kind and currency. At most 366 days. |
| `GET /api/v1/payments?from=&to=&customer=&currency=` | `getPaymentInfoDetail` | My individual payments, with the ERP cash document number. |

**Two kinds of payment**
- `INVOICE`: money applied to open invoices. List the invoices, each with its `amount`, and leave the top-level `amount` out. One `ANDROID_PAYMENTS` row is written per invoice, then `SP_CREATE_OCSH_DOC_FROM_ANDROID_PAYMENTS` runs.
- `DEPOSIT`: an advance not tied to an invoice. Give `amount` and no invoices. One `ANDROID_DIRECT_PAYMENTS` row is written, then `SP_CREATE_OCSH_DOC_FROM_ANDROID_DIRECT_PAYMENTS` runs.

**Shared with sales documents** (`common/IdempotentWriter`): one transaction, the per-user lock, safe retries, `422 erp_rejected` for ERP business errors, and the customer and sales-unit scope checks.

**Differences from legacy**
- **One payment per request instead of a batch.** The device keeps each payment in its outbox with its own key, so one bad payment no longer blocks the others, and a retry can't record the same money twice.
- **All or nothing.** The legacy service could leave some rows staged when a later insert or the procedure failed.
- **Invoice data is taken from the device**, as in legacy, and is not checked against the server's open invoices. Money that was collected must always be recordable even if the invoice changed meanwhile; the ERP procedure has the final say.
- **History:** dates are real dates, not strings, and the kind is `INVOICE`/`DEPOSIT` instead of the Azerbaijani labels; the app translates them.

### Milestone 3: sales document upload

`POST /api/v1/sales-documents` replaces the legacy `createSaleDoc` action.

**Request and response**
- **One document per request.** The `type` is `ORDER`, `SALE`, `RETURN` or `SALE_OVER_DISCOUNT`.
- **An `Idempotency-Key` header is required.** Use a UUID that the device stores with the document in its outbox.
- **Retries are safe.** Repeating a request with the same key and body returns the original answer with `Idempotent-Replayed: true`, and no second document is created. Reusing a key with a different body returns `422 idempotency_key_reused`.
- **Responses:**
  - `201` with the document number when the ERP accepted the document;
  - `422 erp_rejected` with the ERP's own message, for example a credit-limit rule raised by the stored procedure;
  - `403` when the customer, sales unit or warehouse is outside the user's scope;
  - `400 unknown_items` with a list of the items the ERP doesn't know;
  - `503 upload_in_progress` while another upload by the same user is running.

**How it reaches the ERP**
- The lines are staged in `TERMINAL_REQ` and the ERP procedure is called, exactly as the legacy service did:
  - `ORDER` calls `SP_CREATE_REQUEST_DOC_FOR_ORD`;
  - `SALE` and `RETURN` call `SP_CREATE_REQUEST_DOC`;
  - `SALE_OVER_DISCOUNT` calls `SP_CREATE_ORDER_DOC`.
- Unlike the legacy service, the API:
  - wraps the staging and the procedure call in **one transaction**;
  - holds a **per-user application lock** (`sp_getapplock`), so two uploads by the same user can't overwrite each other's staged rows;
  - takes company, branch and device from the user's settings and token, not from the request;
  - checks that the customer, sales unit, warehouse and items are ones the user may use. A van sale must come from the user's own warehouse.
- **Kept as in legacy:** `PRICE` is written as 0 and `AMOUNT` as the device's price × quantity, because the legacy client never sent a unit price.
- **Decided by the server since milestone 8:** the van-sale type and the unit cost (see below).

### Milestone 2: master data for offline work

| Method and path | Replaces legacy action | Notes |
|---|---|---|
| `GET /api/v1/catalog` | `goodsn` | Items with stock and every price list for the user's warehouse (`PARAM_WHS`, falling back to `PARAM_OWHS`). Brand and item-class filters come from `PARAM_BRANDS` and `PARAM_ARTICUL`. Returns `409 open_documents`, with a `documents` list, while a van warehouse has unfinished documents, the same rule the legacy service applied. Store the returned `syncedAt`. |
| `GET /api/v1/sync/status?since=<syncedAt>` | `checkPriceChanges` | Whether prices or the user's warehouse stock changed since the last download. The client sends back the server-issued `syncedAt`, so the phone's clock does not matter. |
| `GET /api/v1/barcodes` | `getBarcodes` | Every barcode, mapped to its item. |
| `GET /api/v1/stock?warehouse=..&warehouse=..` | `getWhsInvListQuantity` | Free stock in up to 30 warehouses. The legacy client's warehouse list is the terminal parameter shown at display order 13 in `/me`. |
| `GET /api/v1/items/{code}/stock?warehouse=..` | `getWhsListQuantity` | Free stock of one item in each of the given warehouses. |
| `GET /api/v1/items/{code}/images` | (new) | The numbers of the item's photos, such as `[0,1,3]`: 0 is `<itemCode>.jpg`, n is `<itemCode>_n.jpg`. Numbers can have gaps and 0 can be missing. 404 `image_not_found` without any. |
| `GET /api/v1/items/{code}/image?number=n` | IIS `~/img/{code}.jpg` | Item photo, read from `ZDROID_IMAGE_DIR`; without `number` the main one. Requires a login, unlike the old public folder. |
| `GET /api/v1/customers` | `customer` | One row per customer **and sales unit** the customer is assigned to under the user's units, with `salesUnitCode` / `salesUnitName`, balance, price code, credit limit and tax code. Legacy returned the same rows without the unit (a customer in 47 units appeared 47 times, indistinguishably). Figures as in legacy: the credit limit is that unit's; the balance is per unit only when the user has exactly that one unit, otherwise company-wide. |
| `GET /api/v1/open-invoices` | `getOpenInvoices` | Unpaid invoices of the user's sales units. |

The large downloads (`/catalog`, `/barcodes`, `/customers`, `/open-invoices`, `/stock`) send an `ETag`. A client that repeats a request with `If-None-Match` gets `304` with no body when the data has not changed. Responses are gzip-compressed.

### Milestone 1: sign-in and reference data

| Method and path | Replaces legacy action | Notes |
|---|---|---|
| `POST /api/v1/auth/login` | `login` | Body: `userId`, `password`, `deviceId`, `deviceType`, `appVersion`. Calls `SP_CREATE_USER_LOGON_DATA`. |
| `POST /api/v1/auth/refresh` | — | Exchanges a refresh token for a new token pair. |
| `GET /api/v1/me` | `config` | User, `scope` and terminal parameters, from `SP_GET_USER_TERM_PARAMS`. |
| `GET /api/v1/sales-units` | `sbelist` | SBE hierarchy under the user's `PARAM_MANAGER`. |
| `GET /api/v1/warehouses` | `getWhsList` | Excluded codes are configurable; default is `07`. |
| `GET /api/v1/exchange-rates?from=&to=` | `getExRates` | ISO dates, both inclusive. The range is limited. |
| `GET /api/v1/app/releases/latest` | `getAppVersion` | Reads `VERSION_INFO` where `APP_NAME = zdroid.app.name`. `downloadable` says whether `ZDROID_APK_FILE` exists. |
| `GET /api/v1/app/releases/latest/apk` | IIS `~/app/ZDroid.apk` | The APK at `ZDROID_APK_FILE`; 404 `apk_not_found` without one. Requires a login, unlike the old public folder. |

When the app is running, the OpenAPI spec is at `/v3/api-docs` and Swagger UI is at `/swagger-ui.html`. Swagger UI is turned off in the `prod` profile.

## Running

**Requirements**
- JDK 25, with `JAVA_HOME` pointing to it.
- No Maven install is needed: the Maven wrapper (`mvnw` / `mvnw.cmd`) downloads Maven 3.9.16 on first use. Stay on 3.9.x for now: IntelliJ's Maven import fails on Maven 3.10, which removed the class `org.apache.maven.project.ProjectUtils` that IntelliJ needs.
- Network access to the ERP SQL Server, ideally the test database `BMSB1_T`.

**Steps**

```powershell
# 1. Local settings (git-ignored)
copy src\main\resources\application-local.example.yml src\main\resources\application-local.yml
#    ...then fill in the DB URL, the login and a JWT secret

# 2. Run
$env:SPRING_PROFILES_ACTIVE = "local"
.\mvnw.cmd spring-boot:run

# Tests
.\mvnw.cmd test

# Runnable jar in target\
.\mvnw.cmd package
```

You can also configure the app with environment variables only:

| Variable | Purpose |
|---|---|
| `ZDROID_DB_URL`, `ZDROID_DB_USER`, `ZDROID_DB_PASSWORD` | Database connection |
| `ZDROID_DB_LEGACY_TLS` | `false` (default), `sha1`, `true`, `3des`, `rc4` or `all`. **The production ERP server needs `sha1`** (checked 2026-12-17 with `-Djavax.net.debug=ssl:handshake`: it speaks TLS 1.2 with `TLS_ECDHE_RSA_WITH_AES_256_CBC_SHA384` but signs the handshake with RSA + SHA-1, which Java 25 no longer offers, so it closes the connection). `sha1` re-allows only `rsa_pkcs1_sha1` handshake signatures, offered last. The other values are for servers older still: `true` for an ERP on an old SQL Server (2008, 2008 R2, or 2012 without the TLS 1.2 updates) that speaks only TLS 1.0. Java 25 refuses TLS 1.0/1.1 and `TLS_RSA_*` cipher suites, and the driver uses TLS for the login even with `encrypt=false`, so without it the connection fails with *"SQL Server did not return a response. The connection has been closed."* It allows those three entries again (`common/LegacyTls`), for the whole JVM, and logs a warning before the "Starting" line. A server on an old Windows (Server 2003) may offer only 3DES or RC4 ciphers: `3des` and `rc4` also offer those (Java leaves them out even when allowed, so they are listed in `jdk.tls.client.cipherSuites`, after Java's own), and `all` disables nothing and goes down to SSL 3.0, only to find out what the server needs. Use the lowest value that connects; to see what a server picks, start once with `-Djavax.net.debug=ssl:handshake` and look at `"server version"`, `"cipher suite"` and `"signature algorithm"` in the ServerHello. If the connection still fails, run `tools\sql-tls-probe.ps1` on a machine that reaches the database: it tries Java's defaults, then this, then 3DES, RC4 and nothing disabled, and shows which one connects. |
| `ZDROID_JWT_SECRET` | Token signing secret, 32+ characters |
| `ZDROID_APP_NAME` | App name; default `ZDroid` |
| `ZDROID_MIN_APP_VERSION` | Minimum client version |
| `ZDROID_PORT` | HTTP port |
| `ZDROID_FLYWAY_ENABLED` | Set it to `true` to let the API create and update the `ZDROID` schema. Default `false`; see "The ZDROID schema" below. |
| `ZDROID_ORDER_APPROVERS` | Comma-separated user ids who may approve sale orders. Default: `ADMIN,ADMIN-1,F008,M001,F003,F010` (the legacy list). |
| `ZDROID_COMPARATIVE_REPORT_URL` | The "Müqayisəli artım faizi" web report shown to order approvers. Defaults to legacy's `https://report.zyklenservices.info:8030/reports/comparative/report`; set it empty to hide the entry. |
| `ZDROID_APK_FILE` | The new app's release APK for in-app updates. Replace it together with the `VERSION_INFO` row (version code). Leave unset for no updates. |
| `ZDROID_IMAGE_DIR` | Folder of item photos (`<itemCode>.jpg`, further ones `<itemCode>_1.jpg`, `_2` and so on), such as the legacy IIS `img` folder or a share. Leave unset for no photos. In `.env` write Windows paths with forward slashes (`D:/FTP/Inventory Images`, no quotes): the file is read as Java properties, where a single `\` is dropped. |

## The ZDROID schema

Uploads need one table that belongs to the API: `ZDROID.IDEMPOTENCY_KEY`, defined in `src/main/resources/db/migration/V1__idempotency_keys.sql`. It lives in its own `ZDROID` schema and never touches ERP tables. **Until the table exists, `POST /sales-documents` fails** with a database error; every other endpoint works.

**Creating it, after your DBA approves**, in one of two ways:
- **Let the API do it.** Start it once with `ZDROID_FLYWAY_ENABLED=true`. Flyway creates the schema, the table and its own history table, `ZDROID.flyway_schema_history`. The SQL login needs rights to create a schema.
  - Flyway 12 Community accepts only SQL Server 2017 (version 14) or newer. On older servers, such as SQL Server 2008, it stops the start, so leave `ZDROID_FLYWAY_ENABLED` unset and use the manual way.
- **Run it by hand.** Run `CREATE SCHEMA ZDROID;` and then the V1 script.

**SQL permissions the API login needs for uploads:**
- `SELECT`, `INSERT` on `ZDROID.IDEMPOTENCY_KEY`;
- `DELETE`, `INSERT` on `TERMINAL_REQ`;
- `SELECT`, `INSERT` on `ANDROID_PAYMENTS` and `ANDROID_DIRECT_PAYMENTS`; `SELECT` on `OCSH_DOC`;
- `SELECT`, `UPDATE (PICK_STATUS)` on `WHS_DOC`; `SELECT` on `WHS_COUNT`; `DELETE`, `INSERT` on `TERMINAL_SAYILMIS_MALLAR`;
- `DELETE`, `INSERT` on `ANDROID_WHS_TRANSFER`; `EXECUTE` on `FN_GET_WHS_AMOUNT`;
- `EXECUTE` on the three `SP_CREATE_*` sales procedures, the two `SP_CREATE_OCSH_DOC_FROM_ANDROID_*` procedures and `SP_CREATE_RINV_DOC_FROM_ANDROID_WHS_TRANSFER`;
- for milestone 6: `SELECT`, `INSERT`, `DELETE` on `BMS_FORM_LOCKS`; `SELECT` on `BMS_FORM`; `SELECT`, `UPDATE`, `DELETE` on `ORD_DOC`/`OBP_TRX`/`OINV_TRX` and `REQ_DOC`/`RBP_TRX`/`RINV_TRX` (`DELETE` on the two line tables only); `UPDATE` on `APPROVAL_TRX`; `EXECUTE` on `SP_UPDATE_INV_IN_SALE_ORDER`, `SP_UPDATE_INV_IN_SALE_REQUEST`, `SP_CLOSE_ORDER`, `SP_SRQ_TO_SOR`, `FN_GET_LAST_SALE_PRICE`, `FN_GET_LAST_PURCHASE_PRICE`, `FN_GET_BP_BALANCE_DATA`, `FN_GET_BP_CREDIT_LIMIT`.

`sp_getapplock` needs no extra rights.

**Housekeeping:** old rows can be deleted after a retention period, for example 90 days, using `CREATED_AT`. There is no clean-up job yet.

## Database check (changes nothing)

`ErpDatabaseCheck` checks the API's SQL against a real database:
- **Every read query** runs for real, inside one transaction that is rolled back.
- **Every write statement** is only compiled by SQL Server, never executed (`sp_describe_undeclared_parameters` with all parameters declared).
- **Every ERP procedure we call** is compared with its parameter list in `sys.parameters`.
- **Two deliberately broken statements** prove that errors are actually caught.

It uses the normal configuration (`.env` / `ZDROID_DB_*`) and is skipped by the normal build:

```
mvnw test -Dtest=ErpDatabaseCheck -Dzdroid.dbcheck=true [-Dzdroid.dbcheck.user=SOME_USER]
```

The report goes to `target/erp-db-check.txt`.

**Result on `BMSB1_T` (SQL Server 2019, 15.0.2000), 2026-12-16: all checks passed.** That run confirmed:
- **All tables, views and columns exist**, including:
  - `WHS_TRANSFER_STATUS_VW` and its `ITEM_COUNT_*` columns;
  - `PICKED_QTY` and the `TARGET_WHS_*` columns on all three transfer line tables;
  - the staging tables;
  - `BMS_FORM_LOCKS`.
- **Every procedure exists** and takes the arguments we pass, in that order. The copy procedures and `SP_SRQ_TO_SOR` have the named parameters we use. `SP_CLOSE_ORDER` is `(@TRX_TYPE_ID, @CC, @TRX_NO, @SET_REC_STATUS, @USER_ID, @HOST_NAME)`.
- **The ZDROID schema and `sp_getapplock`** work with the API's database user.

**Rerun 2026-12-16 with master data loaded: all checks passed.** Users, user parameters, forms (the lock form ids are now real: 3000 for sale orders, 6014 / 6012 / 6006 for transfer requests / orders / shipments) and 48 warehouses were present. Business data (items, prices, stock, customers, sales units, documents) and `BMS_TERM_PARAM_DEF` were still empty, and some warehouses that users refer to (`01`, `11`, `S017`, ...) were missing. **Testing with business data is postponed for now.** Until then, behaviour is covered only by the mocked tests.

**Rerun 2026-12-16 with some business data: all checks passed**, including new guard checks: an empty sales-unit list must match no unit, customer or request (see the smoke check below). The data covers 15–16 Dec 2026: 26 items, 22 customers, 11 orders, 42 requests, 39 invoices and payments, 201 shipment lines, a few transfers and counts. It is not guaranteed to be consistent.

**Not covered yet:**
- **Figures.** With the data not guaranteed to be consistent, totals are not compared with anything yet (see "Next milestones").
- **`SP_GET_USER_TERM_PARAMS` writes.** It inserts default parameter rows for a user who has none, so `GET /me` and the config download can write to `BMS_USER_TERM_PARAMS`, as in legacy. `GET /me` now checks first that the user is still an active terminal user (401 `user_inactive` otherwise): before, a token of a user deleted from `BMS_USER` made the procedure fail on its foreign key (a 500).

## Real-data smoke check (changes nothing)

`RealDataSmokeCheck` calls every read endpoint of the API through the full application (security, scope rules, services, real SQL). It runs as several real users against whatever data is in the database, and fails on any server error (5xx). It is about the API surviving bad data (documents without sales units, lines without headers, missing rows), not about the figures.

- **Users** are chosen from the data: those whose sales units reach the most documents, a branch manager, warehouse users, a configured approver/editor, and a user with no settings at all. Override with `-Dzdroid.smoke.users=U1,U2`.
- **Every document number is tried on every document endpoint.** A number of the wrong kind must give a 4xx, never a crash.
- **Nothing is changed:** every connection is rollback-only (`RollbackOnlyDataSource`). Auto-commit stays off, `commit()` rolls back, and closing rolls back. This matters because some reads write (`SP_GET_USER_TERM_PARAMS`).

```
mvnw test "-Dtest=RealDataSmokeCheck" "-Dzdroid.smoke=true"
```

(In PowerShell, quote the `-D` arguments.) The report goes to `target/real-data-smoke.txt`: per endpoint, the count of each status and error code, and how many lists were empty.

**First run on `BMSB1_T`, 2026-12-16: 6,806 requests as 7 users, 6 server errors, all fixed:**
- **`GET /open-invoices` failed for every user with sales units.** `OPEN_INVOICES_VW` returns `TRX_DATE` as text (`fnFormatDate(..., 'yyyy-MM-dd')`). `Sql.localDate` / `localDateTime` now also accept ISO text.
- **`GET /me` failed for a user missing from `BMS_USER`.** It now returns 401 `user_inactive` (see above).

**Found while reading the results: a scope leak, fixed.** `FN_GET_SBE_HIERARCHY_FROM_LIST('')` returns every sales unit (453 on `BMSB1_T`); with `NULL` it returns none.
- **Sale requests.** A user without sales units but with a warehouse (`PK05`, warehouse `01`) could see every request: 32 instead of the 8 in its own warehouse.
- **All call sites in the API now pass `NULLIF(:list, '')`**, so an empty list matches nothing, whatever the service checks.
- **`SP_BP_OPEN_DOCS` and `SP_BP_DELIVERS`** (customer open orders and deliveries) pass the user's `PARAM_MANAGER` to the function themselves. A user with an empty `PARAM_MANAGER` would see every unit's documents, in legacy as well. We don't change ERP procedures, so the API now drops their rows unless the row's sales unit is in the user's hierarchy, or its warehouse is the user's `PARAM_WHS`.

**Rerun after the fixes: 6,806 requests, no server errors, no commits reached the database.**

**Data findings on `BMSB1_T`** (updated after `BP_COMPANY` and transfer headers were loaded; the rerun still had no server errors and the customer account report now returns accounts):
- **10 of 11 orders (`ORD_DOC`) and all 39 `ACC_DOC` rows (deliveries `DLV…` and invoices) are header-only.** `BP_CODE`, `SBE_CODE`, `SBE_NAME` and `WHS_CODE` are all NULL. They cannot be linked to a customer, sales unit or warehouse, so no scoped report or document endpoint shows them.
- **Line tables are shared.** `OINV_TRX` holds sale-order lines (`SOR…`, header in `ORD_DOC`) as well as transfer-order lines, and `RINV_TRX` holds request lines (`SRQ…` / `CMR…`, header in `REQ_DOC`). Every line has its header. An earlier note said otherwise; that was wrong. One invoice line in `IVC_TRX` has no `ACC_DOC` header.
- **`BMS_TERM_PARAM_DEF` is empty**, so `SP_GET_USER_TERM_PARAMS` (which joins it) returns no parameters for anyone. `/me` used to build `scope` from that list, so the app saw no warehouse even for users with `PARAM_WHS` set, while the server's own checks read `BMS_USER_TERM_PARAMS` and saw it. Found on 2026-12-17 through the app's transfer screen. **Fixed:** `/me` now takes `scope` from `BMS_USER_TERM_PARAMS` like every other endpoint; `params` still comes from the procedure, and is empty until the definitions are loaded.
- **User `RET027` has three parameter names ending in a tab:** `PARAM_BRANCH`, `PARAM_COMPANY` and `PARAM_IMAGE_URL`. The names don't match, so for `RET027` the API sees no company, branch or image URL.

## Legacy parity check (characterization)

`LegacyParityCheck` asks the legacy service and the new API the same read questions, as the same users, against the same database. It compares the answers row by row and figure by figure (tolerance 0.005). Both read the same data, so a difference is a code difference even where the data is inconsistent. Differences are listed for review, not failed on: each one is a legacy bug, an intended change, or an API bug.

The legacy side is a **test copy** of `service/`, run locally under IIS Express:

```
.\tools\start-legacy-copy.ps1            # copies ..\service to target\legacy-service and starts it on :8091
mvnw test "-Dtest=LegacyParityCheck" "-Dzdroid.parity=true" ["-Dzdroid.parity.users=S091,RET017,PK05,ADMIN"]
Stop-Process -Id <pid the script printed>
```

- **The original `service/` folder is never changed.** The copy differs in two places:
  - its connection string comes from the API's `.env` login (test database only, never printed);
  - its `login()` skips the password check, so no real user's password is needed.
- **Only legacy read actions are called.** Each one's C# code, and the procedures it calls (`SP_BP_OPEN_DOCS`, `SP_BP_DELIVERS`, `SP_TRANSFORM_PRICE_LIST_ALL`), were checked to contain no writes.
- **The new API runs with rollback-only connections**, as in the smoke check.
- **Inputs are sent the way the app sent them:** encrypted parameters, empty values included, the account report opened for one sales unit.

The report goes to `target/legacy-parity.txt`.

**Result on `BMSB1_T`, 2026-12-16, users S091 and ADMIN (root SM01), RET017 (store ST020/S020), PK05 (warehouse 01, no sales units):**

| Compared | Result |
|---|---|
| Warehouses, sales units, barcodes, open invoices | Identical |
| Customers (code, balance, credit limit, price code, tax code) | Identical, row for row: the same rows per customer and sales unit (the new API adds the unit to each row) |
| Customer balances report: 72 rows with opening/closing balance, debit, credit, targets, open credit memos | Identical |
| Order status, sales-unit turnover (21 units: sales, discount, profit, cash, bank) | Identical |
| Catalog: 156 item/price-code rows with price, discount, barcode, stock | Identical |
| Customer account (credit-limit screen), customer transactions | Identical where both answer |
| Open requests, orders awaiting approval, payments, open orders, deliveries, delivery status, transfers | Both empty on this data, so not yet compared |

**Every remaining difference is intended:**
- **A user with no sales units (`PK05`):**
  - Legacy gives every sales unit (354), every customer (22) and every open invoice (29), through the `FN_GET_SBE_HIERARCHY_FROM_LIST('')` leak.
  - The new API gives none, or 403 `no_sales_units` for reports.
- **Customer not assigned to the user, or user not an approver:** legacy answers anyway; the new API refuses (403).

**Customer rows (decided 2026-12-16):** one row per customer and sales unit, as in legacy, now with the sales unit on each row so the app can show it and use it for a sale. The check also confirms the new list never repeats a customer/unit pair.

**Legacy bugs seen along the way:**
- **`getInvQtyByWhs` fails** with "Column 'INV_NAME' does not belong to table".
- **`getDoc` fails for a sale order** with "The multi-part identifier B.BP_NAME could not be bound".

So stock by warehouse and the document view could not be compared. The new endpoints for both pass the smoke check.

**Not compared yet:** writes (by design, nothing is written), and the reads whose answers were empty on both sides.
## Write parity check (writes, database restored)

`WriteParityCheck` does each write once through the legacy test copy and once through the new API, as the same user with the same input, both times from the same database state. It then compares what each changed, table by table and row by row. Times set during the run count as equal.

```powershell
.\tools\start-legacy-copy.ps1                      # prints the pid
.\mvnw.cmd test "-Dtest=WriteParityCheck" "-Dzdroid.writes=true" "-Dsurefire.failIfNoSpecifiedTests=false"
Stop-Process -Id <pid>
```

The report goes to `target/write-parity.txt`. The users can be set with `-Dzdroid.writes.sales` (default `S091`), `.van` (`RET017`), `.manager` (`ADMIN`) and `.warehouse` (`PK05`).

**Safety.** It runs only against `BMSB1_T` on a local server (`ErpSandbox` refuses anything else).
1. It takes a full `COPY_ONLY` backup first. The backup file is kept, and the check prints its path.
2. It reverts the database to a database snapshot before every run and at the end.
3. It compares every table with its state before the check, and restores the backup if anything differs.

Reverting disconnects every other session on `BMSB1_T`, so close SSMS windows on it first.

Scenarios that need a document in a given state (an order awaiting approval, an open request) first create one through the new API. That setup is the same before both runs and is not compared.

**Results on `BMSB1_T` (2026-12-16, after the test database was completed: form sequences, cash codes, SQL Server update, a stock count):** 26 of the 28 writes make identical database changes; the other two differ as intended.

| Write | Result |
|---|---|
| Sales documents: order, return, van sale, van sale over discount | **Identical** database changes |
| Payments: invoice payment, deposit | **Identical** |
| Sale order approval: lock, unlock, change line, delete line, approve | **Identical** |
| Sale order cancel | Identical except one intended difference: the new API also records who cancelled (`APPROVAL_TRX.APPROVE_USER_ID`); legacy left it empty. The stock reversal (15 `WHS_LEDGER` rows) and everything else match. |
| Sale request: lock, change line, delete line, cancel, convert to order | **Identical** |
| Label print list, price check, customer location, credit limit, sale target, payment target | **Identical** |
| E-invoice request | Neither changed anything. The test invoice is not an e-invoice source; legacy answered with an empty response, the new API with 404 `invoice_not_found`. |
| Warehouse transfer (`sendWhsTransfer` + `commitWhsTransfer`) | **Identical** |
| Stock counts: start, release, result | **Identical**. The count steps run as the user the count is assigned to (`PICK_USER_ID`); a count without expected lines gets catalog items, as in a blind count. |

**Legacy behaviour seen on failures.** When an ERP procedure fails, legacy keeps what it already committed: the staging rows and, for payments, a half-created cash document (`OCSH_DOC`, `OCSH_TRX`, a customer ledger row in `OBP_TRX`), with the app payment marked as processed (`STATUS = 1`), while the app is told the payment failed. The new API does each write in one transaction and rolls all of it back.
**Bug found and fixed.** Every upload that takes the per-user staging lock failed with 503 `upload_in_progress` on a real database: sales documents, payments, warehouse transfers and stock-count results.
- **Cause:** the SQL Server driver runs Spring transactions as implicit transactions, which open only at the first statement that touches a table. `sp_getapplock` was that first statement, opened nothing, and then refused a transaction-owned lock (-999).
- **Fix:** `UserStagingLock` now reads from `sys.objects` first, which opens the transaction. (`BEGIN TRAN` would nest a second transaction that the driver never commits.) A real timeout is still a 503, and any other failure is a server error.
- **Coverage:** the unit tests mock the lock, and the database check always took it after other statements. `ErpDatabaseCheck` now also takes it as the first statement of a new transaction.

**What the test database needed for this** (all fixed on 2026-12-16; a fresh copy needs the same):
1. The form sequences used by `SP_SET_FORM_COUNTER` (e.g. `dbo.seq_form_8018`), each started at the next number, not at the bigint minimum.
2. Cash register codes in `CSH_MASTER`.
3. A SQL Server update: on 2019 RTM (15.0.2000.5) the order, return, van-sale and transfer procedures stopped with *"An expression services limit has been reached"*.
4. An open stock count (`WHS_DOC`, type 7, `REC_STATUS = 3`, `TERMINAL_FLAG = 1`) assigned to a terminal user.
## Check these against the real database before the first deploy

The unit tests mock the database. The database check above covers SQL validity and procedure signatures, not behaviour. Confirm each item on `BMSB1_T`:

1. **SQL Server version.**
   - Run `SELECT @@VERSION`.
   - If it really is 2008 (the instance is named `SQL08`), the bundled `mssql-jdbc` 13.x driver and TLS settings may not work with it.
   - In that case, try `encrypt=false` on the LAN first, and then decide between an older driver and upgrading SQL Server.
2. **`SP_CREATE_USER_LOGON_DATA` parameter order.** It is called positionally, in the order the legacy code used: user, `''`, deviceId, deviceType, version, appName.
3. **`SP_GET_USER_TERM_PARAMS` columns.** They are read by position: name, desc, value, readOnly, order, hidden.
4. **`EX_RATE.EX_RATE_DATE` column type.** It is read as a date.
5. **A release row for the new app.** Add a `VERSION_INFO` row with `APP_NAME = 'ZDroid'`. Until it exists, `/app/releases/latest` returns 404.
6. **A dedicated SQL login for the API.**
   - It needs `SELECT` on the tables, views and functions used, and `EXECUTE` on the stored procedures used.
   - Do not use `sa`, and do not reuse the legacy `droid` login.
7. **`SP_TRANSFORM_PRICE_LIST_ALL` call.**
   - It is called positionally: sales units, company, warehouse, item-class filter, brand filter.
   - The result columns are read by position: barcode, code, name, brand, quantity, notes, then N price columns and N discount columns.
   - Compare one user's `/catalog` with the legacy `goodsn` output for the same user. The prices, discounts and item count must match.
8. **`OPEN_INVOICES_VW` column order.** The first nine columns are read by position: trxId, trxNo, trxTypeId, trxDate, openAmount, currCode, exRate, exRateCode, bpCode.
9. **Behaviour change in customers.** The legacy `customer` action treated `PARAM_MANAGER = "0"` as "every customer", but its SQL then failed, so that path never returned data. The new API always filters customers by the user's sales-unit hierarchy.
10. **Sales upload: test on `BMSB1_T` only.** This is the first endpoint that creates ERP documents. Upload one document of each type there and compare the result with the same document uploaded through the legacy app. Confirm the following:
    - The `SP_CREATE_*` procedures accept being run inside the caller's transaction. A procedure that issues its own `ROLLBACK` makes the request fail rather than leave half a document, but that should be checked against the SP source.
    - Business errors from the procedures use `RAISERROR`/`THROW`, so error numbers are 50000 or above and the message reaches the user.
    - The `TERMINAL_REQ` column sizes fit the request limits: document number 30 characters, codes 20, item code 50, note 500.
    - Avoid using the same ERP user in the legacy app and the new API at the same time. The legacy service doesn't take the per-user lock, so its uploads can still clash with the new API's.
11. **Payments: test on `BMSB1_T` only.** Upload one invoice payment (split over two invoices) and one deposit, and compare them with the same payments made from the legacy app. Confirm the following:
    - **Leftover rows from legacy failures.** The legacy service had no transaction, so a failed upload could leave rows that the ERP procedure never processed. If the procedure picks up *all* unprocessed rows of a user, the first new-API payment would also turn those leftovers into cash documents. Check for such rows (`STATUS <> 1`) for each user before switching them over, and clear them with the accountant.
    - The two procedures work inside the caller's transaction and raise business errors with numbers of 50000 or above, as for sales.
    - `STATUS = 1` and `NEXT_TRX_NO` are set by the procedure on the rows it processed; the history endpoints rely on that, as the legacy screens did.
    - `PAYMENT_DATE` is a `DATE` column. The history range includes the whole `to` day either way.
12. **Stock counts: test on `BMSB1_T` only.** Take one normal and one blind count through start → upload, and compare `TERMINAL_SAYILMIS_MALLAR` with what the legacy app writes for the same counts. Confirm the following:
    - **Who reads `TERMINAL_SAYILMIS_MALLAR`:** a SQL Agent job at midnight turns the uploaded rows into the real count document (confirmed by the team). Until then a re-upload simply replaces the rows.
    - **Pick status after the midnight job.** The API treats `N` as not started, `I` as in progress and anything else as closed. If the job leaves a processed count at `I`, a device could upload it again the next day, and the following night's job would process it a second time.
    - **Column types.** Legacy wrote `POSTED_QTY` and `IS_BLIND` as text (`N'12.0'`, `N'1'`); the API binds a decimal and an integer. Both convert if the columns are numeric. If they are text columns, check that the midnight job still parses the values.
    - `WHS_COUNT` has one row per item; the line query keeps legacy's `DISTINCT` in case the barcode join multiplies rows.
13. **Order approval, requests and locks: test on `BMSB1_T` only.** Take one order and one request through open → edit a line → delete a line → approve/cancel/convert, and compare with the legacy app. Confirm the following:
    - **`BMS_FORM_LOCKS` column names.** Legacy inserted without a column list; the API names `FORM_VALUE, FORM_ID, LOCK_TYPE, USER_ID, LOCK_DATE`, which is the order legacy read them in. Also check whether the desktop ERP shows a lock taken from the app, and whether the desktop writes its own locks to the same table.
    - **The stored procedures** `SP_UPDATE_INV_IN_SALE_ORDER`, `SP_UPDATE_INV_IN_SALE_REQUEST`, `SP_CLOSE_ORDER` and `SP_SRQ_TO_SOR` work inside the caller's transaction, and their parameter order matches legacy's. `SP_CLOSE_ORDER` now gets the user's `PARAM_COMPANY` instead of the hard-coded `'1000'`.
    - **`SP_SRQ_TO_SOR` errors.** Does it report problems only through `@ERROR_MESSAGE`, or also by raising them? Both reach the user. With a message the API rolls back, so check that a message never means "done, with a warning".
    - **`APPROVAL_TRX` on cancel.** Legacy also set `APPROVE_STATUS = 1` when cancelling, and the API keeps that. Check with whoever reads `APPROVAL_TRX` whether a cancelled order should get a different status.
    - `ORD_DOC.PROBLEM_FLAG` and `REQ_DOC.INTERNET_FLAG` are read as 0/1.
14. **Warehouse transfers: test on `BMSB1_T` only.** Send one transfer out of and one into a van warehouse, and compare the documents with the legacy ones. Confirm that `SP_CREATE_RINV_DOC_FROM_ANDROID_WHS_TRANSFER` works inside the caller's transaction and raises business errors (such as the amount limit) with numbers of 50000 or above.
15. **Transfer workflows: test on `BMSB1_T` only.** Take one transfer through request → order → approval → shipment → count → receipt with a van user, and compare with the legacy app. Confirm the following:
    - **`SP_COPY_TO_ITI`, `SP_COPY_TO_IRO` and `SP_COPY_TO_ITO`** take `@SYSTEM_NO, @USER, @HOST, @ERROR_MESSAGE` as legacy called them. Check that an empty message means success and any text means nothing was done, since the API rolls back on a message.
    - **`SP_UPDATE_INV_IN_TRANSFER_ORDER`, `SP_UPDATE_INV_IN_TRANSFER_OUT` and `SP_CLOSE_ORDER` (type 41)** work inside the caller's transaction, with legacy's parameter order.
    - **`WHS_TRANSFER_STATUS_VW`** has the columns the API reads (`TRX_NO, TRX_DATE, SRC/TRG_WHS_CODE` and `_NAME`, `CC, REC_STATUS, ITEM_COUNT, ITEM_COUNT_N/R/I/Q/P/C`), and the meaning of the counts matches the labels in the README.
    - **`RINV_TRX`, `OINV_TRX` and `INV_TRX`** all have `POSTED_QTY`, `PICKED_QTY` and the three `TARGET_WHS_*` columns. Legacy's query assumed so.
    - **The rules for who may run which step** (receiving warehouse receives, supplying warehouse converts and ships) match how the company works.
16. **Reports: compare figures once there is business data.** The database check runs every report query on `BMSB1_T`, but the tables are empty, so only names, types and signatures are checked. Once data exists, compare each report with the legacy app for the same user and period. Confirm the following:
    - **`SP_INV_MVMNT_BY_TRX` column order.** Its columns are read by position (their names are Azerbaijani): id, date text, document, before, change, after, counterpart code, counterpart name.
    - **`SP_DELETED_INVENTORY_BY_DETAILS_FOR_STORE` and `SP_TRX_FOR_RETURN` column names.** They are read by name.
    - **`SP_CHECK_PRICE` status.** `@status` is a `BIT`, so the procedure's "2" (not a store user, unknown barcode) arrives as 1, the same as a mismatch. The message tells them apart.
    - **Dates in the customer transaction list.** It now uses `>= from AND < to + 1 day`. Legacy used `BETWEEN` on date strings, which would drop the last day if `TRX_DATE` carries a time. Other reports keep `BETWEEN`, so that they match the ERP functions they combine with.
    - **Who sees which report.** The new rules ("Who sees what" above) are stricter than legacy. A manager who used to read another unit's figures will now get 403.
17. **Remaining writes: test on `BMSB1_T` only.** Do each action once through the new API and once through the legacy app, and compare. Confirm the following:
    - **`SP_SIN_TO_VHF` outside a transaction.** It must work with autocommit and leave a type-78 `REQ_DOC` whose `DOC_NO` is the invoice. Check that a cancelled e-invoice request has `REC_STATUS = 5`: other requests count as "already requested".
    - **Refused orders.** The pick status 'C' rule matches the orders the legacy screen showed in red.
    - **Who may.** Location for in-scope customers only, targets for branch managers only, credit limits company-wide for editors. Check these rules match how the company works.
    - **Labels.** `SP_INSERT_BARCODE_PRINT_DATA` works inside the caller's transaction, and the ERP's label print reads the list as before.

## Project layout

All packages are under `src/main/java/az/inci/zdroid/api/`.

| Package | Contents |
|---|---|
| `auth/` | Login, refresh, JWT issuing, BMS_USER access |
| `user/` | `/me`, terminal parameters, `UserScope` (server-side data scope) |
| `masterdata/` | Warehouses, sales units, exchange rates |
| `catalog/` | Item catalog and prices, sync status, barcodes, stock, item photos |
| `customers/` | Customers, open invoices; location, credit limit and targets |
| `invoices/` | E-invoice requests |
| `labels/` | Label print list |
| `sales/` | Sales document upload |
| `payments/` | Payment upload and payment history |
| `counts/` | Stock counts: list, take, give back, upload the result |
| `transfers/` | Warehouse transfer requests and the warehouse value limit; transfer order approval; transfer status, counting and the copy steps |
| `documents/` | Document locks (`BMS_FORM_LOCKS`) and the line types shared by orders and requests |
| `orders/` | Sale order approval; cancelling orders refused in picking |
| `requests/` | Open sale requests |
| `reports/` | Reports, document view, customer locations and returnable sales, price check; scope rules in `ReportScopes` |
| `app/` | Release info |
| `common/` | Error handling, request-id and app-version filters, JDBC helpers, and the upload framework (`IdempotentWriter`, `UserStagingLock`, `IdempotencyStore`) |
| `config/` | Security, OpenAPI, ETag filter, typed `zdroid.*` properties |

## Next milestones

The API now covers every legacy action the app uses. What is left:

1. **Characterization tests.** Reads: done where the data has rows; see "Legacy parity check". Repeat it on the real business database (it only reads). Writes: done. All 28 write scenarios match legacy, apart from two intended differences; see "Write parity check".
2. **The new Android app.** It is built against this API: sign-in and the offline catalog first, then sales upload, then the rest.
3. **Deployment.** A dedicated SQL login with only the rights the API needs, HTTPS, and a `VERSION_INFO` row for `ZDroid`.
