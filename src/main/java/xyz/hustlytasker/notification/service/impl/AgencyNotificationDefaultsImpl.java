package xyz.hustlytasker.notification.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.notification.entity.AgencyNotificationDefault;
import xyz.hustlytasker.notification.repository.AgencyNotificationDefaultRepository;
import xyz.hustlytasker.notification.service.AgencyNotificationChannel;
import xyz.hustlytasker.notification.service.AgencyNotificationDefaults;
import xyz.hustlytasker.notification.service.AgencyNotificationEvent;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@Service
@RequiredArgsConstructor
public class AgencyNotificationDefaultsImpl implements AgencyNotificationDefaults {

    private final AgencyNotificationDefaultRepository repository;
    private final Clock clock;

    @Override
    @Transactional(readOnly = true)
    public boolean allows(String profileId, AgencyNotificationEvent event, AgencyNotificationChannel channel) {
        if (!event.supports(channel)) {
            return false;
        }
        if (event.locked() || profileId == null) {
            // §7.5 / W5-A: a locked row always sends (save never stores one for it).
            return true;
        }
        return repository.findByProfileIdAndEventAndChannel(profileId, event.name(), channel.name())
                .map(AgencyNotificationDefault::isEnabled)
                .orElse(true);
    }

    @Override
    @Transactional(readOnly = true)
    public List<Cell> matrix(String profileId) {
        Map<String, Boolean> stored = new java.util.HashMap<>();
        for (AgencyNotificationDefault row : repository.findByProfileId(profileId)) {
            stored.put(row.getEvent() + "|" + row.getChannel(), row.isEnabled());
        }
        List<Cell> cells = new ArrayList<>();
        for (AgencyNotificationEvent event : AgencyNotificationEvent.values()) {
            for (AgencyNotificationChannel channel : AgencyNotificationChannel.values()) {
                boolean available = event.supports(channel);
                boolean enabled = available
                        && (event.locked() || stored.getOrDefault(event.name() + "|" + channel.name(), true));
                cells.add(new Cell(event, channel, available, enabled, event.locked()));
            }
        }
        return cells;
    }

    @Override
    @Transactional
    public List<Cell> save(String profileId, String userId,
                           Map<AgencyNotificationEvent, Map<AgencyNotificationChannel, Boolean>> changes) {
        LocalDateTime now = LocalDateTime.now(clock);
        changes.forEach((event, byChannel) -> byChannel.forEach((channel, enabled) -> {
            if (!event.switchable(channel) || enabled == null) {
                return;
            }
            AgencyNotificationDefault row = repository
                    .findByProfileIdAndEventAndChannel(profileId, event.name(), channel.name())
                    .orElseGet(() -> AgencyNotificationDefault.builder()
                            .profileId(profileId).event(event.name()).channel(channel.name()).build());
            row.setEnabled(enabled);
            row.setUpdatedById(userId);
            row.setUpdatedAt(now);
            repository.save(row);
        }));
        return matrix(profileId);
    }
}
