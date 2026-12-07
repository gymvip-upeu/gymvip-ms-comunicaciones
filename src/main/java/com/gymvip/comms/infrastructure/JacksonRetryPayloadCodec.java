package com.gymvip.comms.infrastructure;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gymvip.comms.domain.RetryPayload;
import com.gymvip.comms.domain.RetryPayloadCodec;
import org.springframework.stereotype.Component;

/** Retains the original default Jackson configuration and persisted property names. */
@Component
public class JacksonRetryPayloadCodec implements RetryPayloadCodec {
    private final ObjectMapper mapper=new ObjectMapper();

    @Override public String encode(RetryPayload payload) {
        try { return mapper.writeValueAsString(payload); }
        catch(JsonProcessingException invalid) {
            throw new IllegalArgumentException("Contenido de comunicación no serializable");
        }
    }
    @Override public RetryPayload decode(String persisted) {
        try { return mapper.readValue(persisted,RetryPayload.class); }
        catch(JsonProcessingException invalid) {
            throw new IllegalArgumentException("Contenido reintentable no válido");
        }
    }
}
