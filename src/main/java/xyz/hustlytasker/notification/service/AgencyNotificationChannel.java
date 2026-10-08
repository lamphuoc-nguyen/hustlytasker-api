package xyz.hustlytasker.notification.service;

/**
 * VX-E18 — channels of the matrix. EMAIL and IN_APP exist; SLACK and WHATSAPP are listed so the matrix can show them,
 * but nothing sends through them (no integration is connected or built), so they are never stored or switched.
 */
public enum AgencyNotificationChannel {
    EMAIL,
    IN_APP,
    SLACK,
    WHATSAPP;

    public boolean exists() {
        return this == EMAIL || this == IN_APP;
    }
}
