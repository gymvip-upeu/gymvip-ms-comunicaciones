package com.gymvip.comms;

import com.gymvip.comms.domain.WhatsAppService;
import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import static org.junit.jupiter.api.Assertions.*;

/** Bytecode checks enforce the concrete retry-codec boundary, not a package rename. */
class RetryCodecArchitectureTest {
    private String bytecode(Class<?> type)throws Exception {
        try(var input=type.getResourceAsStream("/"+type.getName().replace('.','/')+".class")) {
            assertNotNull(input);return new String(input.readAllBytes(),StandardCharsets.ISO_8859_1);
        }
    }
    @Test void businessServiceHasNoJacksonOrConcreteInfrastructureDependency()throws Exception {
        String code=bytecode(WhatsAppService.class);
        assertFalse(code.contains("com/fasterxml/jackson"),"Business retry orchestration still constructs or invokes Jackson");
        assertFalse(code.contains("com/gymvip/comms/infrastructure"),"The service must depend on its port, never its adapter");
    }
    @Test void retryCodecPortAndPayloadUseOnlyDomainAndJdkTypes()throws Exception {
        for(String name:new String[]{"RetryPayloadCodec","RetryPayload"}) {
            Class<?> type=assertDoesNotThrow(()->Class.forName("com.gymvip.comms.domain."+name));
            String code=bytecode(type);
            for(String forbidden:new String[]{"com/fasterxml/","org/springframework/","jakarta/persistence/","com/gymvip/comms/infrastructure/"})
                assertFalse(code.contains(forbidden),name+" depends on "+forbidden);
        }
    }
    @Test void compositionInjectsThePortAndTheTechnicalAdapterImplementsIt(){
        Class<?> port=assertDoesNotThrow(()->Class.forName("com.gymvip.comms.domain.RetryPayloadCodec"));
        assertTrue(port.isInterface());
        assertTrue(Arrays.stream(WhatsAppService.class.getDeclaredFields()).anyMatch(field->field.getType()==port));
        assertTrue(Arrays.stream(WhatsAppService.class.getConstructors()).anyMatch(constructor->Arrays.asList(constructor.getParameterTypes()).contains(port)));
        Class<?> adapter=assertDoesNotThrow(()->Class.forName("com.gymvip.comms.infrastructure.JacksonRetryPayloadCodec"));
        assertTrue(port.isAssignableFrom(adapter));
    }
}
