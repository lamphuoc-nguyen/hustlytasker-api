package xyz.hustlytasker.common.util;

import xyz.hustlytasker.common.constant.AppConstants;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

public class DateUtils {

    private DateUtils() {}

    // Convert thời gian sang chuỗi (VD: 07/08/2026 21:56:00)
    public static String formatDateTime(LocalDateTime dateTime) {
        if (dateTime == null) {
            return null;
        }
        DateTimeFormatter formatter = DateTimeFormatter.ofPattern(AppConstants.DATE_TIME_FORMAT);
        return dateTime.format(formatter);
    }
}