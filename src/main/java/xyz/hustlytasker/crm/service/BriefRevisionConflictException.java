package xyz.hustlytasker.crm.service;

import lombok.Getter;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.crm.dto.response.ClientBriefResponse;

/**
 * Video review R3 (V01) — a Brief save made on a revision that is no longer the stored one. {@code ClientController} answers
 * it with 409 / 1616 and the CURRENT brief as {@code data}, so the editor can offer "Keep mine" (re-save on the new
 * revision) or "Use theirs" without another round trip. Nothing was written.
 */
@Getter
public class BriefRevisionConflictException extends AppException {

    private final transient ClientBriefResponse current;

    public BriefRevisionConflictException(ClientBriefResponse current) {
        super(ErrorCode.BRIEF_REVISION_CONFLICT);
        this.current = current;
    }
}
