package xyz.hustlytasker.crm.dto.request;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDate;

/**
 * VX-NAV-TIMELINE — a project's own period. Both null clears it back to automatic, where the project is described
 * by its tasks' deadlines instead. The two are set together on purpose: one date alone is not a period, and the
 * screen that writes this offers a single toggle, not two independent fields.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SetClientTimelineRequest {

    private LocalDate startDate;

    private LocalDate endDate;
}
