package com.gymvip.comms;

import com.gymvip.comms.domain.WhatsAppService;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

class AttemptStoreArchitectureTest {
    private String bytecode(Class<?> type) throws Exception {
        try (var input = type.getResourceAsStream("/" + type.getName().replace('.', '/') + ".class")) {
            assertNotNull(input);
            return new String(input.readAllBytes(), StandardCharsets.ISO_8859_1);
        }
    }

    @Test void serviceDependsOnTheStorePortWithoutSpringDataOrPersistenceExceptions() throws Exception {
        String code = bytecode(WhatsAppService.class);
        for (String forbidden : new String[]{"CommunicationAttemptRepository", "org/springframework/data/",
                "org/springframework/dao/", "com/gymvip/comms/infrastructure/"}) {
            assertFalse(code.contains(forbidden), "Service depends on " + forbidden);
        }
        Class<?> port = Class.forName("com.gymvip.comms.domain.CommunicationAttemptStore");
        assertTrue(Arrays.stream(WhatsAppService.class.getDeclaredFields()).anyMatch(field -> field.getType() == port));
        assertTrue(Arrays.stream(WhatsAppService.class.getConstructors())
                .anyMatch(constructor -> Arrays.asList(constructor.getParameterTypes()).contains(port)));
    }

    @Test void storeContractHasNoFrameworkDependenciesAndJpaImplementsIt() throws Exception {
        Class<?> port = Class.forName("com.gymvip.comms.domain.CommunicationAttemptStore");
        Class<?> conflict = Class.forName("com.gymvip.comms.domain.AttemptReservationConflictException");
        assertTrue(port.isInterface());
        for (Class<?> type : new Class<?>[]{port, conflict}) {
            for (String forbidden : new String[]{"org/springframework/", "jakarta/persistence/",
                    "com/gymvip/comms/infrastructure/"}) {
                assertFalse(bytecode(type).contains(forbidden), type.getSimpleName() + " depends on " + forbidden);
            }
        }
        Class<?> adapter = Class.forName("com.gymvip.comms.infrastructure.JpaCommunicationAttemptStore");
        assertTrue(port.isAssignableFrom(adapter));
        assertThrows(ClassNotFoundException.class,
                () -> Class.forName("com.gymvip.comms.domain.CommunicationAttemptRepository"));
    }
}
