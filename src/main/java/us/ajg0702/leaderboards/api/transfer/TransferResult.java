package us.ajg0702.leaderboards.api.transfer;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Describes the committed outcome of a transfer attempt. */
public final class TransferResult {
    public enum Status {
        TRANSFERRED,
        NO_SOURCE_DATA,
        TARGET_CONFLICT
    }

    private final Status status;
    private final int boardsTransferred;
    private final int boardsMerged;
    private final int extrasTransferred;
    private final int extrasMerged;
    private final List<String> conflictingBoards;
    private final boolean extrasConflict;

    TransferResult(Status status, int boardsTransferred, int boardsMerged,
                   int extrasTransferred, int extrasMerged,
                   List<String> conflictingBoards, boolean extrasConflict) {
        this.status = status;
        this.boardsTransferred = boardsTransferred;
        this.boardsMerged = boardsMerged;
        this.extrasTransferred = extrasTransferred;
        this.extrasMerged = extrasMerged;
        this.conflictingBoards = Collections.unmodifiableList(new ArrayList<>(conflictingBoards));
        this.extrasConflict = extrasConflict;
    }

    public Status getStatus() {
        return status;
    }

    public boolean isTransferred() {
        return status == Status.TRANSFERRED;
    }

    public int getBoardsTransferred() {
        return boardsTransferred;
    }

    public int getBoardsMerged() {
        return boardsMerged;
    }

    public int getExtrasTransferred() {
        return extrasTransferred;
    }

    public int getExtrasMerged() {
        return extrasMerged;
    }

    public List<String> getConflictingBoards() {
        return conflictingBoards;
    }

    public boolean hasExtrasConflict() {
        return extrasConflict;
    }
}
