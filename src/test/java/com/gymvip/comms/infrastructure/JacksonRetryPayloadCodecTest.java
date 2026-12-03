package com.gymvip.comms.infrastructure;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gymvip.comms.domain.ChannelType;
import com.gymvip.comms.domain.RetryPayload;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class JacksonRetryPayloadCodecTest {
    final JacksonRetryPayloadCodec codec=new JacksonRetryPayloadCodec();
    @Test void legacyWhatsAppSnapshotRetainsItsOriginalLanguageAndParameters()throws Exception {
        String original="""
                {"channel":"WHATSAPP","templateName":"membership_expiry_reminder","language":"en_US",
                 "parameters":["Synthetic","Plan","2026-12-01","7"],"subject":null,"variables":null}
                """;
        var payload=codec.decode(original);
        assertEquals(ChannelType.WHATSAPP,payload.channel());assertEquals("en_US",payload.language());
        assertEquals(List.of("Synthetic","Plan","2026-12-01","7"),payload.parameters());
        assertEquals(new ObjectMapper().readTree(original),new ObjectMapper().readTree(codec.encode(payload)));
    }
    @Test void legacyEmailSnapshotRetainsSubjectTemplateAndNestedVariables()throws Exception {
        String original="""
                {"channel":"EMAIL","templateName":"notice","language":null,"parameters":null,
                 "subject":"Renewal","variables":{"name":"Synthetic","count":2,"active":true,"items":["A","B"]}}
                """;
        var payload=codec.decode(original);
        assertEquals(ChannelType.EMAIL,payload.channel());assertEquals("Renewal",payload.subject());
        assertEquals("notice",payload.templateName());assertEquals(2,payload.variables().get("count"));
        assertEquals(new ObjectMapper().readTree(original),new ObjectMapper().readTree(codec.encode(payload)));
    }
    @Test void nonAsciiContentSurvivesWithoutChangingTheSnapshot(){
        var payload=new RetryPayload(ChannelType.EMAIL,"notice",null,null,"Aviso",Map.of("name","Persona de prueba ñá"));
        assertEquals(payload,codec.decode(codec.encode(payload)));
    }
    @Test void invalidOrUnsupportedPersistedJsonFailsWithoutEchoingPrivateContent(){
        for(String invalid:List.of("private-content", "{\"channel\":\"UNSUPPORTED\"}","{\"channel\":\"EMAIL\",\"unexpected\":true}")) {
            var failure=assertThrows(IllegalArgumentException.class,()->codec.decode(invalid));
            assertEquals("Contenido reintentable no válido",failure.getMessage());assertNull(failure.getCause());
        }
    }
}
