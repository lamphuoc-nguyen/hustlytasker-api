package xyz.hustlytasker.hq.dto.response;

import xyz.hustlytasker.hq.entity.HqBoardVisibility;

import java.util.List;

/**
 * VX-R14 — who may open one HQ board, and who decides that. {@code members} is the list the screen edits;
 * {@code alwaysAllowed} is everyone the rule lets in regardless — the agency's admins and the board's creator — so the
 * screen can show the real effective access instead of implying the list is the whole of it.
 */
public record HqBoardAccessResponse(
        String boardId,
        String boardName,
        HqBoardVisibility visibility,
        List<HqBoardResponse.Person> members,
        List<HqBoardResponse.Person> alwaysAllowed,
        /** The caller may change this (the board's creator, or an agency admin). */
        boolean canEdit
) {
}
