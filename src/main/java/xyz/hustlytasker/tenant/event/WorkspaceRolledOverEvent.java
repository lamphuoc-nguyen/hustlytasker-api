package xyz.hustlytasker.tenant.event;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.Setter;

@Getter
@RequiredArgsConstructor
public class WorkspaceRolledOverEvent {
    private final String sourceWorkspaceId;
    private final String newWorkspaceId;
    private final String userId;

    @Setter
    private int tasksCopied = 0;
}