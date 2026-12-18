package az.inci.zdroid.api.sales;

/**
 * Kinds of document the app creates offline, with the legacy {@code trxMode} / {@code REQ_TYPE}
 * value and the ERP procedure that turns the staged rows into a document (as in the legacy
 * {@code createSaleDoc}).
 */
public enum SalesDocumentType {

    /** Customer order, from the order warehouse (legacy ORDER_MODE). */
    ORDER(1, "SP_CREATE_REQUEST_DOC_FOR_ORD"),
    /** Van sale (invoice) from the user's own warehouse (legacy SALES_MODE). */
    SALE(2, "SP_CREATE_REQUEST_DOC"),
    /** Customer return (legacy RETURN_MODE). */
    RETURN(5, "SP_CREATE_REQUEST_DOC"),
    /** Van sale with a discount above the allowed maximum; becomes an order awaiting approval (legacy SALES_OVER_DISC_MODE). */
    SALE_OVER_DISCOUNT(6, "SP_CREATE_ORDER_DOC");

    private final int legacyCode;
    private final String procedure;

    SalesDocumentType(int legacyCode, String procedure) {
        this.legacyCode = legacyCode;
        this.procedure = procedure;
    }

    public int legacyCode() {
        return legacyCode;
    }

    public String procedure() {
        return procedure;
    }

    /** Van-sale types are always issued from the user's own (van) warehouse. */
    public boolean isVanSale() {
        return this == SALE || this == SALE_OVER_DISCOUNT;
    }
}
