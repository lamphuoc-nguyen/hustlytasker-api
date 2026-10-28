package xyz.hustlytasker.task.util;

import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.dto.request.UpdateTaskRequest;
import java.util.*;

/** Presentation metadata only: removing a property never clears its value or changes authorization. */
public final class TaskProperties {
    private TaskProperties() {}
    public static final List<String> BUILT_INS = List.of("MANAGER", "ASSIGNEE", "DEADLINE", "TASK_TYPE", "PRICING",
            "PERIOD", "TAGS", "RAW_FOOTAGE", "BROLLS", "COLLECT_FILES", "SUBMISSION_FOLDER", "REFERENCES");
    public static List<String> catalog(List<String> customAndBuiltIns) {
        var all = new LinkedHashSet<>(BUILT_INS);
        if (customAndBuiltIns != null) all.addAll(customAndBuiltIns);
        return List.copyOf(all);
    }
    public static void initialise(Task task, Object selection, List<String> available) {
        var all = catalog(available);
        if (selection == null || "FULL".equals(selection)) {
            task.setPropertySet(all.toArray(String[]::new)); task.setPropertySetOrigin("FULL");
        } else if ("MINIMAL".equals(selection)) {
            task.setPropertySet(new String[]{"ASSIGNEE", "DEADLINE"}); task.setPropertySetOrigin("MINIMAL");
        } else if (selection instanceof List<?> list && list.size() <= 100) {
            var keys = new LinkedHashSet<String>();
            for (Object key : list) {
                if (!(key instanceof String s) || !all.contains(s)) throw unknown();
                keys.add(s);
            }
            task.setPropertySet(keys.toArray(String[]::new)); task.setPropertySetOrigin("CUSTOM");
        } else throw unknown();
    }
    public static List<String> effective(Task task) {
        if (task.getPropertySet() != null) return List.of(task.getPropertySet());
        return task.getLegacyPropertyCatalog() == null ? BUILT_INS : List.of(task.getLegacyPropertyCatalog());
    }
    public static String[] touched(UpdateTaskRequest r) {
        var keys = new LinkedHashSet<String>();
        if (r.getManagerId()!=null) keys.add("MANAGER");
        if (r.getDeadline()!=null || r.getDeadlineDate()!=null || r.getClearDeadline()!=null) keys.add("DEADLINE");
        if (r.getType()!=null) keys.add("TASK_TYPE");
        if (r.getValue()!=null || r.getWageVND()!=null || r.getJobPriceUSD()!=null || r.getExchangeRate()!=null) keys.add("PRICING");
        if (r.getPayrollPeriodId()!=null) keys.add("PERIOD");
        if (r.getCollectFilesLink()!=null) keys.add("COLLECT_FILES");
        if (r.getResources()!=null) {
            var parts=TaskResourceFormat.parseResources(r.getResources());
            if (!parts.linkRaw().isBlank()) keys.add("RAW_FOOTAGE");
            if (!parts.linkBroll().isBlank()) keys.add("BROLLS");
            if (!parts.submissionFolder().isBlank()) keys.add("SUBMISSION_FOLDER");
        }
        if (r.getReferences()!=null) keys.add("REFERENCES");
        return keys.toArray(String[]::new);
    }
    public static AppException unknown() { return new AppException(ErrorCode.TASK_PROPERTY_UNKNOWN); }
}
