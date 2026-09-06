@org.springframework.modulith.ApplicationModule(
    allowedDependencies = {"common::entity", "common::config", "tenant::service", "auth::service"}
)
package xyz.hustlytasker.availability;
