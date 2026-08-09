package us.ajg0702.leaderboards.api.transfer;

/** Raised when a transfer could not be committed. The database is rolled back first. */
public class TransferDataException extends Exception {
    public TransferDataException(String message, Throwable cause) {
        super(message, cause);
    }
}
