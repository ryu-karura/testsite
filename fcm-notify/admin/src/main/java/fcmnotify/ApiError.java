package fcmnotify;

/** API のエラー応答（{"error": message, "code": code} とステータス）。 */
public class ApiError extends RuntimeException {
    private final int status;
    private final String code;

    public ApiError(int status, String message) {
        this(status, message, null);
    }

    public ApiError(int status, String message, String code) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public int status() {
        return status;
    }

    /** 画面が応答を見分けるための名前。不要なら null。 */
    public String code() {
        return code;
    }
}
