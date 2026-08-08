@org.springframework.modulith.ApplicationModule(
        allowedDependencies = {
                "user::entity",
                "user::service",
                "user::dto-response",
                "common::exception",
                "common::dto-response",
                "common::util"
        }
)
package xyz.hustlytasker.auth;
