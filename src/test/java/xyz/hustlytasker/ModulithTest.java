package xyz.hustlytasker;

import org.junit.jupiter.api.Test;
import org.springframework.modulith.core.ApplicationModules;

class ModulithTest {

    private final ApplicationModules modules = ApplicationModules.of(HustlytaskerApiApplication.class);

    @Test
    void verifyModulithStructure() {
        // Print modules structure
        modules.forEach(System.out::println);

        // Verify module boundaries
        modules.verify();
    }
}
