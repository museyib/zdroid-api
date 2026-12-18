package az.inci.zdroid.api.transfers;

import java.util.Arrays;
import java.util.Optional;

/**
 * The stages a transfer between warehouses goes through in the ERP:
 * request (ITR) → order (IRO, needs approval) → shipment out of the source (ITO) → receipt into
 * the target (ITI, created by the ERP from the shipment).
 */
public enum TransferStage {
    REQUEST(53, "RINV_DOC", "RINV_TRX"),
    ORDER(41, "OINV_DOC", "OINV_TRX"),
    SHIPMENT(6, "INV_DOC", "INV_TRX");

    private final int trxTypeId;
    private final String headerTable;
    private final String lineTable;

    TransferStage(int trxTypeId, String headerTable, String lineTable) {
        this.trxTypeId = trxTypeId;
        this.headerTable = headerTable;
        this.lineTable = lineTable;
    }

    public int trxTypeId() {
        return trxTypeId;
    }

    /** Fixed table names, never user input, so they may be formatted into SQL. */
    public String headerTable() {
        return headerTable;
    }

    public String lineTable() {
        return lineTable;
    }

    public static Optional<TransferStage> ofTrxType(int trxTypeId) {
        return Arrays.stream(values()).filter(s -> s.trxTypeId == trxTypeId).findFirst();
    }
}
