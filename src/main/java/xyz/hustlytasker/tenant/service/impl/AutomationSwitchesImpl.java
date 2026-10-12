package xyz.hustlytasker.tenant.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.tenant.entity.WorkspaceSettings;
import xyz.hustlytasker.tenant.repository.WorkspaceSettingsRepository;
import xyz.hustlytasker.tenant.service.AutomationSwitches;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class AutomationSwitchesImpl implements AutomationSwitches {

    private final WorkspaceSettingsRepository settingsRepository;

    @Override
    @Transactional(readOnly = true)
    public Switches of(String workspaceId) {
        // A task orphaned by a workspace hard delete (Task.workspaceId ON DELETE SET NULL; Rating-blocked tasks stay) has
        // no workspace: it runs on the defaults like any workspace without a row — findById(null) would throw instead.
        if (workspaceId == null) {
            return Switches.defaults(null);
        }
        return settingsRepository.findById(workspaceId).map(Switches::from).orElseGet(() -> Switches.defaults(workspaceId));
    }

    @Override
    @Transactional(readOnly = true)
    public Map<String, Switches> of(Collection<String> workspaceIds) {
        // Same for a batch: null ids are not looked up, and still get the defaults (LinkedHashMap takes a null key).
        List<String> ids = workspaceIds.stream().filter(Objects::nonNull).distinct().toList();
        Map<String, WorkspaceSettings> saved = ids.isEmpty() ? Map.of() : settingsRepository.findAllById(ids).stream()
                .collect(Collectors.toMap(WorkspaceSettings::getWorkspaceId, Function.identity()));
        Map<String, Switches> result = new LinkedHashMap<>();
        for (String workspaceId : workspaceIds) {
            WorkspaceSettings settings = workspaceId == null ? null : saved.get(workspaceId);
            result.putIfAbsent(workspaceId, settings == null ? Switches.defaults(workspaceId) : Switches.from(settings));
        }
        return result;
    }
}
