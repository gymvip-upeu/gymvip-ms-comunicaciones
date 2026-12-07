package com.gymvip.comms.domain;

/** The persistence adapter could not reserve the dispatch before provider contact. */
public class AttemptReservationConflictException extends RuntimeException {
    public AttemptReservationConflictException(Throwable cause) {
        super("No se pudo reservar el intento de comunicación.", cause);
    }
}
