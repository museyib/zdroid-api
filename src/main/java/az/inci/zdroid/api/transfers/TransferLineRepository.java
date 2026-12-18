package az.inci.zdroid.api.transfers;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Lines of the three transfer stages, legacy {@code getTransferOut}: request (RINV_TRX), order
 * (OINV_TRX) and shipment (INV_TRX). Legacy joined INV_BARCODE into the line query, which repeated
 * a line once per barcode and dropped items without one; here barcodes are read separately and
 * attached to their line.
 */
@Repository
public class TransferLineRepository {

    private static final int CHUNK = 1000;

    private final JdbcClient jdbc;

    public TransferLineRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public List<TransferLine> findLines(TransferStage stage, String trxNo) {
        List<TransferLine> lines = jdbc.sql("""
                        SELECT TRX.TRX_ID, TRX.INV_CODE, TRX.INV_NAME, TRX.QTY - TRX.POSTED_QTY, TRX.PICKED_QTY,
                               ISNULL(TRX.TARGET_WHS_QTY, 0), ISNULL(TRX.TARGET_WHS_SALES_QTY, 0),
                               ISNULL(TRX.TARGET_WHS_TRANSFERS_QTY, 0)
                        FROM %s TRX
                        WHERE TRX.TRX_NO = :trxNo
                        ORDER BY TRX.TRX_ID""".formatted(stage.lineTable()))
                .param("trxNo", trxNo)
                .query((rs, n) -> new TransferLine(rs.getLong(1), rs.getString(2), rs.getString(3),
                        rs.getBigDecimal(4), rs.getBigDecimal(5), rs.getBigDecimal(6), rs.getBigDecimal(7),
                        rs.getBigDecimal(8), List.of()))
                .list();
        Map<String, List<String>> barcodes = barcodesOf(lines.stream().map(TransferLine::itemCode).distinct().toList());
        return lines.stream().map(l -> l.withBarcodes(
                barcodes.getOrDefault(l.itemCode().toUpperCase(Locale.ROOT), List.of()))).toList();
    }

    /** One line, if it belongs to the document: item code and the open quantity (QTY - POSTED_QTY). */
    public java.util.Optional<LineRef> findLine(TransferStage stage, String trxNo, long lineId) {
        return jdbc.sql("""
                        SELECT INV_CODE, QTY - POSTED_QTY FROM %s
                        WHERE TRX_NO = :trxNo AND TRX_ID = :lineId""".formatted(stage.lineTable()))
                .param("trxNo", trxNo)
                .param("lineId", lineId)
                .query((rs, n) -> new LineRef(rs.getString(1), rs.getBigDecimal(2)))
                .optional();
    }

    public int countLines(TransferStage stage, String trxNo) {
        return jdbc.sql("SELECT COUNT(*) FROM %s WHERE TRX_NO = :trxNo".formatted(stage.lineTable()))
                .param("trxNo", trxNo)
                .query(Integer.class)
                .single();
    }

    private Map<String, List<String>> barcodesOf(List<String> itemCodes) {
        Map<String, LinkedHashSet<String>> found = new HashMap<>();
        for (int i = 0; i < itemCodes.size(); i += CHUNK) {
            jdbc.sql("SELECT INV_CODE, BAR_CODE FROM INV_BARCODE WHERE INV_CODE IN (:codes) ORDER BY INV_CODE, BAR_CODE")
                    .param("codes", itemCodes.subList(i, Math.min(i + CHUNK, itemCodes.size())))
                    .query((rs, n) -> {
                        found.computeIfAbsent(rs.getString(1).toUpperCase(Locale.ROOT), k -> new LinkedHashSet<>())
                                .add(rs.getString(2));
                        return null;
                    })
                    .list();
        }
        Map<String, List<String>> result = new HashMap<>();
        found.forEach((code, set) -> result.put(code, new ArrayList<>(set)));
        return result;
    }

    /**
     * @param quantity                    open quantity of the line (QTY - POSTED_QTY)
     * @param pickedQuantity              PICKED_QTY: for a shipment, what the receiving warehouse counted
     * @param targetWarehouseQuantity     stock of the item in the target warehouse
     * @param targetWarehouseSales        TARGET_WHS_SALES_QTY as stored on the line
     * @param targetWarehouseTransfers    TARGET_WHS_TRANSFERS_QTY as stored on the line
     */
    public record TransferLine(long lineId, String itemCode, String itemName, BigDecimal quantity,
                               BigDecimal pickedQuantity, BigDecimal targetWarehouseQuantity,
                               BigDecimal targetWarehouseSales, BigDecimal targetWarehouseTransfers,
                               List<String> barcodes) {

        TransferLine withBarcodes(List<String> codes) {
            return new TransferLine(lineId, itemCode, itemName, quantity, pickedQuantity, targetWarehouseQuantity,
                    targetWarehouseSales, targetWarehouseTransfers, List.copyOf(codes));
        }
    }

    public record LineRef(String itemCode, BigDecimal openQuantity) {
    }
}
