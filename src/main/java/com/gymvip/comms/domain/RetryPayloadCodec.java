package com.gymvip.comms.domain;

/** Serialization port for durable retry snapshots; the domain does not choose a JSON library. */
public interface RetryPayloadCodec {
    String encode(RetryPayload payload);
    RetryPayload decode(String persisted);
}
