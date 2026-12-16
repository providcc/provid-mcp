package cc.provid.mcp.platform;

/** Unified domain/protocol error raised by platform, data and action layers. */
public final class Problem extends RuntimeException {
    private final int status;
    private final String code;

    public Problem(int status, String code) {
        this(status, code, code);
    }

    public Problem(int status, String code, String message) {
        super(message == null || message.isBlank() ? code : message);
        this.status = status;
        this.code = code;
    }

    public int status() {
        return status;
    }

    public String code() {
        return code;
    }

    public static void require(boolean ok, String code) {
        if (!ok) throw new Problem(400, code);
    }

    public static void allowed(boolean ok) {
        if (!ok) throw new Problem(403, "DATASET_UNAVAILABLE");
    }

    public static String id(String value) {
        require(
                value != null && value.matches("[A-Za-z_][A-Za-z_0-9]{0,62}"),
                "INVALID_IDENTIFIER");
        return value;
    }
}
