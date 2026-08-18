package xyz.hustlytasker.tenant.event;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
public class WorkspaceHardDeletedEvent {
    private final String workspaceId;
}