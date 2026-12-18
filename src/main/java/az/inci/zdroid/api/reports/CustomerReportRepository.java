package az.inci.zdroid.api.reports;

import static az.inci.zdroid.api.common.Sql.nvarchar;

import az.inci.zdroid.api.common.Sql;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Customer, order-status and document queries of the legacy reports, with bound parameters.
 * Sales-unit lists are always the user's own (checked by the service); legacy took them from the app.
 * FN_GET_SBE_HIERARCHY_FROM_LIST('') returns every sales unit, so each call wraps the list in
 * NULLIF(..., ''): an empty list then matches nothing.
 */
@Repository
public class CustomerReportRepository {

    private final JdbcClient jdbc;

    public CustomerReportRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Legacy {@code bpbalance}: opening, turnover and closing balance per customer and sales unit,
     * with targets and open credit-memo requests. Legacy passed no company to the ERP function; nor
     * does this, so the figures match.
     */
    public List<CustomerBalance> balances(String salesUnits, LocalDate from, LocalDate to) {
        return jdbc.sql("""
                        SELECT BT.BP_CODE, BT.BP_NAME, BT.SBE_CODE, BT.SBE_NAME, BT.BALANCE_OPEN_OPR, BT.TURNOVER_CRD_OPR,
                               BT.TURNOVER_DBT_OPR, BT.BALANCE_CLOSE_OPR, ISNULL(SB.SALE_TARGET, 0), ISNULL(SB.PAYMENT_TARGET, 0),
                               ISNULL(RT.AMOUNT_OPR, 0)
                        FROM DBO.FN_GET_BP_TURNOVER_DATA(NULL, NULL, NULL, :from, :to) BT
                        JOIN DBO.FN_GET_SBE_HIERARCHY_FROM_LIST(NULLIF(:sbe, '')) H ON H.SBE_CODE = BT.SBE_CODE
                        LEFT JOIN SBE_BP SB ON SB.BP_CODE = BT.BP_CODE AND SB.SBE_CODE = BT.SBE_CODE
                        LEFT JOIN (SELECT BP_CODE, SBE_CODE, SUM(AMOUNT_OPR) AS AMOUNT_OPR FROM REQ_DOC
                                   WHERE TRX_TYPE_ID = 70 AND REC_STATUS = 3 GROUP BY BP_CODE, SBE_CODE) RT
                               ON RT.BP_CODE = BT.BP_CODE AND RT.SBE_CODE = BT.SBE_CODE
                        ORDER BY BT.SBE_NAME, BT.BP_NAME""")
                .param("from", from)
                .param("to", to)
                .param("sbe", salesUnits)
                .query((rs, n) -> new CustomerBalance(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        zero(rs, 5), zero(rs, 6), zero(rs, 7), zero(rs, 8), zero(rs, 9), zero(rs, 10), zero(rs, 11)))
                .list();
    }

    /**
     * Legacy {@code bpTurnoverData} (the credit-limit screen): one customer's balance per sales unit
     * in the user's hierarchy. Legacy matched codes with LIKE '%x%' and returned an arbitrary first row.
     */
    public List<CustomerAccount> accounts(String company, String customer, String salesUnits, LocalDate from,
                                          LocalDate to) {
        return jdbc.sql("""
                        SELECT BM.BP_CODE, BM.BP_NAME, SB.SBE_CODE, SM.SBE_NAME,
                               DBO.FN_BP_BLN_LOC_FOR_SBE(:cc, BM.BP_CODE, SB.SBE_CODE, NULL, :dayBefore, NULL),
                               -DBO.FN_BP_TVR_LOC_FOR_SBE(:cc, BM.BP_CODE, SB.SBE_CODE, NULL, :from, :to, -1, NULL),
                               DBO.FN_BP_TVR_LOC_FOR_SBE(:cc, BM.BP_CODE, SB.SBE_CODE, NULL, :from, :to, 1, NULL),
                               DBO.FN_BP_BLN_LOC_FOR_SBE(:cc, BM.BP_CODE, SB.SBE_CODE, NULL, :to, NULL),
                               SB.CREDIT_LIMIT_OPR, ISNULL(SB.SALE_TARGET, 0), ISNULL(SB.PAYMENT_TARGET, 0)
                        FROM BP_MASTER BM
                        INNER JOIN BP_COMPANY BC ON BC.BP_CODE = BM.BP_CODE AND BC.CC = :cc
                        INNER JOIN SBE_BP SB ON SB.BP_CODE = BM.BP_CODE
                        INNER JOIN SBE_MASTER SM ON SM.SBE_CODE = SB.SBE_CODE
                        INNER JOIN DBO.FN_GET_SBE_HIERARCHY_FROM_LIST(NULLIF(:sbe, '')) H ON H.SBE_CODE = SB.SBE_CODE
                        WHERE BM.BP_CODE = :bp
                        ORDER BY SM.SBE_NAME""")
                .param("cc", company)
                .param("dayBefore", from.minusDays(1))
                .param("from", from)
                .param("to", to)
                .param("sbe", salesUnits)
                .param("bp", customer)
                .query((rs, n) -> new CustomerAccount(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        zero(rs, 5), zero(rs, 6), zero(rs, 7), zero(rs, 8), rs.getBigDecimal(9), zero(rs, 10), zero(rs, 11)))
                .list();
    }

    /**
     * Legacy {@code getBpTrxList}: a customer's transactions with the running balance after each.
     * As in legacy, a customer's transactions under sales units no longer linked to the customer
     * (former reps) are included; they show the customer's history.
     *
     * @param itemFilter item code, or part of an item name; null for none
     * @param types      transaction types; empty for all
     * @param customer   one customer, or null for all the user's
     */
    public List<CustomerTransaction> transactions(String company, String salesUnits, String customer,
                                                  LocalDate from, LocalDate to, String itemFilter, List<Integer> types) {
        String sql = """
                SELECT DISTINCT BT.TRX_NO, BT.TRX_ID, BT.TRX_DATE, BT.BP_CODE, BT.BP_NAME, BT.SBE_CODE, BT.SBE_NAME,
                       CASE WHEN BT.TRX_TYPE_ID IN (19, 35) THEN BT.AMOUNT_OPR + BT.TAX_AMOUNT_OPR ELSE BT.AMOUNT_OPR END,
                       DBO.FN_BP_BLN_OPR_WITH_TRX_ID_FOR_SBE(:cc, BT.BP_CODE, BT.SBE_CODE, BT.TRX_ID),
                       BT.TRX_TYPE_ID, BT.PAY_METHOD_CODE, BT.INVOICE_NUMBER, BT.TAXED_FLAG
                FROM BP_TRX_VW BT
                LEFT JOIN IVC_TRX IT ON BT.TRX_NO = IT.TRX_NO
                WHERE BT.CC = :cc AND BT.TRX_DATE >= :from AND BT.TRX_DATE < :toExclusive"""
                // Legacy getBpTrxList: one customer's entries also under sales units no longer theirs; all customers only
                // under the user's units.
                + (customer == null
                        ? " AND BT.SBE_CODE IN (SELECT SBE_CODE FROM DBO.FN_GET_SBE_HIERARCHY_FROM_LIST(NULLIF(:sbe, '')))"
                        : " AND BT.BP_CODE = :bp"
                          + " AND (BT.SBE_CODE IN (SELECT SBE_CODE FROM DBO.FN_GET_SBE_HIERARCHY_FROM_LIST(NULLIF(:sbe, '')))"
                          + " OR BT.SBE_CODE NOT IN (SELECT SBE_CODE FROM SBE_BP WHERE BP_CODE = :bp))")
                + (itemFilter == null ? "" : " AND (IT.INV_CODE = :item OR IT.INV_NAME LIKE :itemLike ESCAPE '\\')")
                + (types.isEmpty() ? "" : " AND BT.TRX_TYPE_ID IN (:types)")
                + " ORDER BY BT.TRX_ID";
        var spec = jdbc.sql(sql)
                .param("cc", company)
                .param("from", from)
                .param("toExclusive", to.plusDays(1))
                .param("sbe", salesUnits);
        if (customer != null) {
            spec = spec.param("bp", customer);
        }
        if (itemFilter != null) {
            spec = spec.param("item", itemFilter).param("itemLike", "%" + escapeLike(itemFilter) + "%");
        }
        if (!types.isEmpty()) {
            spec = spec.param("types", types);
        }
        return spec.query((rs, n) -> new CustomerTransaction(rs.getString(1), rs.getLong(2), Sql.localDate(rs, 3),
                        rs.getString(4), rs.getString(5), rs.getString(6), rs.getString(7), zero(rs, 8), zero(rs, 9),
                        rs.getInt(10), rs.getString(11), rs.getString(12), rs.getBoolean(13)))
                .list();
    }

    /** Legacy {@code bpOpenCreditMemoRequests} (was HTML): approved credit-memo requests (type 70) not yet used. */
    public List<CreditMemoRequest> openCreditMemoRequests(String customer, String salesUnits) {
        return jdbc.sql("""
                        SELECT R.TRX_NO, R.TRX_DATE, R.SBE_CODE, R.WHS_CODE, R.AMOUNT_OPR
                        FROM REQ_DOC R
                        JOIN DBO.FN_GET_SBE_HIERARCHY_FROM_LIST(NULLIF(:sbe, '')) H ON H.SBE_CODE = R.SBE_CODE
                        WHERE R.BP_CODE = :bp AND R.TRX_TYPE_ID = 70 AND R.REC_STATUS = 3
                        ORDER BY R.TRX_DATE, R.TRX_NO""")
                .param("sbe", salesUnits)
                .param("bp", customer)
                .query((rs, n) -> new CreditMemoRequest(rs.getString(1), Sql.localDate(rs, 2), rs.getString(3),
                        rs.getString(4), zero(rs, 5)))
                .list();
    }

    /**
     * Legacy {@code bporderstatus}: per customer, sale orders (type 3) by record status and lines by
     * pick status. Rows of the units' warehouses count too, as in legacy; legacy's join repeated those
     * rows once per unit in the hierarchy.
     */
    public List<OrderStatusRow> orderStatus(String company, String salesUnits) {
        return jdbc.sql("""
                        SELECT A.BP_CODE, A.BP_NAME, A.SBE_CODE, A.SBE_NAME, A.WHS_CODE, A.RS, A.RS0, A.RS1, A.RS2, A.RS3, A.DLV,
                               A.ITEM_COUNT, A.ITEM_COUNT_N, A.ITEM_COUNT_R, A.ITEM_COUNT_I, A.ITEM_COUNT_A, A.ITEM_COUNT_Q,
                               A.ITEM_COUNT_P, A.ITEM_COUNT_C
                        FROM DBO.DBOARD_PROCESSING_STAT_VW A
                        WHERE A.CC = :cc AND A.TRX_TYPE_ID = 3
                          AND (A.SBE_CODE IN (SELECT SBE_CODE FROM DBO.FN_GET_SBE_HIERARCHY_FROM_LIST(NULLIF(:sbe, '')))
                               OR A.WHS_CODE IN (SELECT M.WHS_CODE FROM SBE_MASTER M
                                                 JOIN DBO.SPLIT(:sbe, ',') R ON R.ITEM = M.SBE_CODE))
                        ORDER BY A.BP_NAME""")
                .param("cc", company)
                .param("sbe", salesUnits)
                .query((rs, n) -> new OrderStatusRow(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getString(5), rs.getInt(6), new OrderStatusRow.ByStatus(rs.getInt(7), rs.getInt(8),
                        rs.getInt(9), rs.getInt(10)), rs.getInt(11), rs.getInt(12),
                        new OrderStatusRow.LinesByPickStatus(rs.getInt(13), rs.getInt(14), rs.getInt(15),
                                rs.getInt(16), rs.getInt(17), rs.getInt(18), rs.getInt(19))))
                .list();
    }

    /** Legacy {@code sbeDelivers}: per customer, delivery documents in progress. */
    public List<DeliveryStatusRow> deliveryStatus(String company, String salesUnits) {
        return jdbc.sql("""
                        SELECT V.BP_CODE, V.BP_NAME, V.SBE_CODE, V.SBE_NAME, V.WHS_CODE, V.ITEM_COUNT
                        FROM DBO.VW_DELIVERY_STAT V
                        JOIN DBO.FN_GET_SBE_HIERARCHY_FROM_LIST(NULLIF(:sbe, '')) H ON H.SBE_CODE = V.SBE_CODE
                        WHERE V.CC = :cc
                        ORDER BY V.BP_NAME""")
                .param("sbe", salesUnits)
                .param("cc", company)
                .query((rs, n) -> new DeliveryStatusRow(rs.getString(1), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getString(5), rs.getInt(6)))
                .list();
    }

    /** Legacy {@code bpOpenDocs}: SP_BP_OPEN_DOCS limits rows to the user's units and warehouse itself. */
    public List<CustomerDocument> openOrders(String customer, String userId) {
        // The procedure returns only the description of the pick status; this is the one for C.
        String refused = jdbc.sql("SELECT PICK_STATUS_DESC FROM INV_PICK_STATUS WHERE PICK_STATUS = 'C'")
                .query(String.class)
                .optional()
                .map(String::trim)
                .orElse(null);
        return jdbc.sql("SET NOCOUNT ON; EXEC DBO.SP_BP_OPEN_DOCS ?, ?")
                .params(nvarchar(customer), nvarchar(userId))
                .query((rs, n) -> {
                    String pick = rs.getString("PICK_STATUS");
                    boolean isRefused = rs.getInt("TRX_TYPE_ID") == SALE_ORDER_TYPE && refused != null && pick != null
                            && refused.equals(pick.trim());
                    return document(rs, pick, null, null, isRefused);
                })
                .list();
    }

    /** Legacy {@code bpDelivers}: SP_BP_DELIVERS limits rows to the user's units and warehouse itself. */
    public List<CustomerDocument> deliveries(String customer, String userId) {
        return jdbc.sql("SET NOCOUNT ON; EXEC DBO.SP_BP_DELIVERS ?, ?")
                .params(nvarchar(customer), nvarchar(userId))
                .query((rs, n) -> document(rs, null, rs.getString("SHIP_STATUS"), rs.getString("DRIVER"), false))
                .list();
    }

    /** Legacy {@code getBpInvExchReport}: items customers hold on exchange. */
    public List<ExchangeItem> exchangeItems(String salesUnits) {
        return jdbc.sql("""
                        SELECT DISTINCT BE.BP_CODE, BM.BP_NAME, BE.INV_CODE, IM.INV_NAME, BE.QTY, BE.VALID_DAYS
                        FROM BP_EXCH BE
                        JOIN SBE_BP SB ON BE.BP_CODE = SB.BP_CODE
                        JOIN DBO.FN_GET_SBE_HIERARCHY_FROM_LIST(NULLIF(:sbe, '')) H ON H.SBE_CODE = SB.SBE_CODE
                        JOIN BP_MASTER BM ON BE.BP_CODE = BM.BP_CODE
                        JOIN INV_MASTER IM ON BE.INV_CODE = IM.INV_CODE
                        ORDER BY BM.BP_NAME, IM.INV_NAME""")
                .param("sbe", salesUnits)
                .query((rs, n) -> new ExchangeItem(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getBigDecimal(5), (Integer) rs.getObject(6)))
                .list();
    }

    /**
     * Legacy {@code getTrxForReturn}: the customer's past sales of the item that a return of the
     * quantity can refer to, oldest needed last, with the running total in {@code quantityTotal}.
     */
    public List<ReturnableSale> returnableSales(String customer, String itemCode, BigDecimal quantity) {
        return jdbc.sql("SET NOCOUNT ON; EXEC DBO.SP_TRX_FOR_RETURN ?, ?, ?")
                .params(nvarchar(customer), nvarchar(itemCode), quantity)
                .query((rs, n) -> new ReturnableSale(rs.getString("TRX_NO"), rs.getLong("TRX_ID"),
                        Sql.localDate(rs, rs.findColumn("TRX_DATE")), rs.getBigDecimal("QTY"),
                        rs.getBigDecimal("UNIT_PRICE_LOC"), rs.getBigDecimal("DISCOUNT_RATIO"),
                        rs.getString("SBE_CODE"), rs.getBigDecimal("QTY_SUM")))
                .list();
    }

    /** Legacy {@code getCustomerLocation}, for all the user's customers at once (legacy: one call per list row). */
    public List<CustomerLocation> locations(String salesUnits) {
        return jdbc.sql("""
                        SELECT D.TARGET_CODE, MAX(D.LATITUDE), MAX(D.LONGITUDE)
                        FROM DELIVER_POINT_COORDINATE D
                        WHERE D.TARGET_CODE IN (SELECT S.BP_CODE FROM SBE_BP S
                                                JOIN DBO.FN_GET_SBE_HIERARCHY_FROM_LIST(NULLIF(:sbe, '')) H ON H.SBE_CODE = S.SBE_CODE)
                        GROUP BY D.TARGET_CODE""")
                .param("sbe", salesUnits)
                .query((rs, n) -> new CustomerLocation(rs.getString(1), rs.getString(2), rs.getString(3)))
                .list();
    }

    public Optional<CustomerLocation> location(String customer) {
        return jdbc.sql("SELECT TOP 1 TARGET_CODE, LATITUDE, LONGITUDE FROM DELIVER_POINT_COORDINATE WHERE TARGET_CODE = :bp")
                .param("bp", customer)
                .query((rs, n) -> new CustomerLocation(rs.getString(1), rs.getString(2), rs.getString(3)))
                .optional();
    }

    // --- documents ----------------------------------------------------------------------------

    /**
     * Header of a sale request (SRQ), order (SOR), invoice or credit memo (SIN/SCM) or delivery
     * (DLV) document. The legacy routing by number prefix is kept: the type picks the tables.
     */
    /**
     * The header. Customer and sales unit come from the header when it has them, otherwise from the customer
     * transaction (legacy getdoc read them only there: invoices copied from a delivery and many orders leave the
     * header's empty). The warehouse likewise falls back to the first line's.
     */
    public Optional<DocumentHeader> documentHeader(DocumentKind kind, String trxNo) {
        return jdbc.sql("""
                        SELECT TOP 1 A.TRX_NO, A.TRX_DATE, A.TRX_TYPE_ID, A.REC_STATUS, X.BP_CODE, BM.BP_NAME,
                               X.SBE_CODE, SM.SBE_NAME, X.WHS_CODE, A.PAY_METHOD_CODE, A.INVOICE_NUMBER, A.TAXED_FLAG,
                               A.AMOUNT_OPR, WM.WHS_NAME
                        FROM %s A
                        OUTER APPLY (SELECT TOP 1 B.BP_CODE, B.SBE_CODE FROM %s B WHERE B.TRX_NO = A.TRX_NO) B
                        OUTER APPLY (SELECT TOP 1 L.WHS_CODE FROM %s L WHERE L.TRX_NO = A.TRX_NO ORDER BY L.TRX_ID) L
                        CROSS APPLY (SELECT COALESCE(NULLIF(A.BP_CODE, ''), B.BP_CODE) AS BP_CODE,
                                            COALESCE(NULLIF(A.SBE_CODE, ''), B.SBE_CODE) AS SBE_CODE,
                                            COALESCE(NULLIF(A.WHS_CODE, ''), L.WHS_CODE) AS WHS_CODE) X
                        LEFT JOIN BP_MASTER BM ON BM.BP_CODE = X.BP_CODE
                        LEFT JOIN SBE_MASTER SM ON SM.SBE_CODE = X.SBE_CODE
                        LEFT JOIN WHS_MASTER WM ON WM.WHS_CODE = X.WHS_CODE
                        WHERE A.TRX_NO = :trxNo""".formatted(kind.headerTable, kind.customerTable, kind.lineTable))
                .param("trxNo", trxNo)
                .query((rs, n) -> new DocumentHeader(rs.getString(1), Sql.localDate(rs, 2), rs.getInt(3), rs.getInt(4),
                        rs.getString(5), rs.getString(6), rs.getString(7), rs.getString(8), rs.getString(9),
                        rs.getString(10), rs.getString(11), rs.getBoolean(12), zero(rs, 13), rs.getString(14)))
                .optional();
    }

    public List<DocumentLine> documentLines(DocumentKind kind, String trxNo) {
        return jdbc.sql("""
                        SELECT L.TRX_ID, L.INV_CODE, L.INV_NAME, IM.BARCODE, IM.INV_BRAND_CODE, L.WHS_CODE, L.UOM,
                               L.UOM_FACTOR, L.QTY, L.UNIT_PRICE_ORG, L.CURR_CODE, L.DISCOUNT_RATIO, L.DISCOUNT_ORG,
                               L.AMOUNT_ORG, L.TAX_AMOUNT_OPR, %s
                        FROM %s L
                        LEFT JOIN INV_MASTER IM ON IM.INV_CODE = L.INV_CODE
                        WHERE L.TRX_NO = :trxNo
                        ORDER BY L.TRX_ID""".formatted(kind.openLineExpression, kind.lineTable))
                .param("trxNo", trxNo)
                .query((rs, n) -> new DocumentLine(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getString(5), rs.getString(6), rs.getString(7), rs.getBigDecimal(8), zero(rs, 9),
                        zero(rs, 10), rs.getString(11), zero(rs, 12), zero(rs, 13), zero(rs, 14), zero(rs, 15),
                        rs.getBoolean(16)))
                .list();
    }

    private static final int SALE_ORDER_TYPE = 3;

    private static CustomerDocument document(ResultSet rs, String pickStatus, String shipStatus, String driver,
                                             boolean refused) throws SQLException {
        String date = rs.getString("TRX_DATE");
        return new CustomerDocument(rs.getString("TRX_NO"), date == null ? null : LocalDate.parse(date.trim()),
                rs.getInt("TRX_TYPE_ID"), rs.getInt("REC_STATUS"), rs.getString("REC_STATUS_DESC"),
                zero(rs, rs.findColumn("AMOUNT_OPR")), rs.getString("WHS_CODE"), rs.getString("WHS_NAME"),
                rs.getString("SBE_CODE"), rs.getString("SBE_NAME"), rs.getInt("FORM_ID"), pickStatus, shipStatus,
                driver, refused);
    }

    private static BigDecimal zero(ResultSet rs, int column) throws SQLException {
        BigDecimal v = rs.getBigDecimal(column);
        return v == null ? BigDecimal.ZERO : v;
    }

    static String escapeLike(String s) {
        return s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_").replace("[", "\\[");
    }

    /** Document kinds by number prefix, as legacy {@code getdoc} and {@code getOrderForStatsByNo} routed them. */
    public enum DocumentKind {
        SALE_REQUEST("SRQ", "REQ_DOC", "RBP_TRX", "RINV_TRX", "CASE WHEN L.NEXT_TRX_NO IS NULL THEN 1 ELSE 0 END"),
        SALE_ORDER("SOR", "ORD_DOC", "OBP_TRX", "OINV_TRX", "1"),
        INVOICE("SIN", "ACC_DOC", "BP_TRX", "IVC_TRX", "1"),
        CREDIT_MEMO("SCM", "ACC_DOC", "BP_TRX", "IVC_TRX", "1"),
        DELIVERY("DLV", "ACC_DOC", "BP_TRX", "INV_TRX", "1");

        final String marker;
        final String headerTable;
        /** The customer-transaction table: legacy getdoc took the customer and sales unit from it. */
        final String customerTable;
        final String lineTable;
        final String openLineExpression;

        DocumentKind(String marker, String headerTable, String customerTable, String lineTable, String openLineExpression) {
            this.marker = marker;
            this.headerTable = headerTable;
            this.customerTable = customerTable;
            this.lineTable = lineTable;
            this.openLineExpression = openLineExpression;
        }

        /** Legacy looked for the marker anywhere in the number, in this order. */
        public static Optional<DocumentKind> of(String trxNo) {
            String upper = trxNo.toUpperCase(java.util.Locale.ROOT);
            for (DocumentKind k : values()) {
                if (upper.contains(k.marker)) {
                    return Optional.of(k);
                }
            }
            return Optional.empty();
        }
    }

    public record CustomerBalance(String customerCode, String customerName, String salesUnitCode,
                                  String salesUnitName, BigDecimal openingBalance, BigDecimal credit,
                                  BigDecimal debit, BigDecimal closingBalance, BigDecimal saleTarget,
                                  BigDecimal paymentTarget, BigDecimal openCreditMemoRequests) {
    }

    /** @param creditLimit null when none is set */
    public record CustomerAccount(String customerCode, String customerName, String salesUnitCode,
                                  String salesUnitName, BigDecimal openingBalance, BigDecimal credit,
                                  BigDecimal debit, BigDecimal closingBalance, BigDecimal creditLimit,
                                  BigDecimal saleTarget, BigDecimal paymentTarget) {
    }

    /** @param balance the customer's balance with this sales unit after the transaction */
    public record CustomerTransaction(String trxNo, long trxId, LocalDate date, String customerCode,
                                      String customerName, String salesUnitCode, String salesUnitName,
                                      BigDecimal amount, BigDecimal balance, int trxType, String payMethod,
                                      String invoiceNumber, boolean taxed) {
    }

    public record CreditMemoRequest(String trxNo, LocalDate date, String salesUnitCode, String warehouseCode,
                                    BigDecimal amount) {
    }

    /**
     * @param orders          sale orders in total
     * @param deliveries      orders in delivery (legacy sent it; the app never showed it)
     * @param lines           order lines in total
     */
    public record OrderStatusRow(String customerCode, String customerName, String salesUnitCode,
                                 String salesUnitName, String warehouseCode, int orders, ByStatus byStatus,
                                 int deliveries, int lines, LinesByPickStatus linesByPickStatus) {

        /** Record status 0 open, 1 pending, 2 awaiting approval, 3 approved. */
        public record ByStatus(int open, int pending, int awaitingApproval, int approved) {
        }

        /** Pick status N, R, I, A, Q, P, C. */
        public record LinesByPickStatus(int notPicked, int toPick, int inProgress, int assigned, int partlyPicked,
                                        int picked, int cancelled) {
        }
    }

    public record DeliveryStatusRow(String customerCode, String customerName, String salesUnitCode,
                                    String salesUnitName, String warehouseCode, int documents) {
    }

    /**
     * @param pickStatus open orders only, as the ERP describes it (INV_PICK_STATUS.PICK_STATUS_DESC)
     * @param shipStatus deliveries only, as is {@code driver}
     * @param refused    a sale order refused or cancelled in picking (pick status C), which the
     *                   order-status screen may cancel. Legacy compared the description text in the app.
     */
    public record CustomerDocument(String trxNo, LocalDate date, int trxType, int status, String statusText,
                                   BigDecimal amount, String warehouseCode, String warehouseName,
                                   String salesUnitCode, String salesUnitName, int formId, String pickStatus,
                                   String shipStatus, String driver, boolean refused) {
    }

    /** @param validDays BP_EXCH.VALID_DAYS (legacy called it expireDate) */
    public record ExchangeItem(String customerCode, String customerName, String itemCode, String itemName,
                               BigDecimal quantity, Integer validDays) {
    }

    /** @param price UNIT_PRICE_LOC; @param quantityTotal running total up to this sale */
    public record ReturnableSale(String trxNo, long trxId, LocalDate date, BigDecimal quantity, BigDecimal price,
                                 BigDecimal discount, String salesUnitCode, BigDecimal quantityTotal) {
    }

    public record CustomerLocation(String customerCode, String latitude, String longitude) {
    }

    public record DocumentHeader(String trxNo, LocalDate date, int trxType, int status, String customerCode,
                                 String customerName, String salesUnitCode, String salesUnitName,
                                 String warehouseCode, String payMethod, String invoiceNumber, boolean taxed,
                                 BigDecimal amount, String warehouseName) {
    }

    /** @param open false for sale-request lines already copied to an order */
    public record DocumentLine(long lineId, String itemCode, String itemName, String barcode, String brand,
                               String warehouseCode, String unit, BigDecimal unitFactor, BigDecimal quantity,
                               BigDecimal price, String currency, BigDecimal discountPercent,
                               BigDecimal discountAmount, BigDecimal amount, BigDecimal tax, boolean open) {
    }
}
