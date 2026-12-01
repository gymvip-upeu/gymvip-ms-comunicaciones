package com.gymvip.comms;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.junit.jupiter.api.Assertions.*;

/** Runs only in the explicit PostgreSQL CI step; never attempts a local database. */
@SpringBootTest
@EnabledIfEnvironmentVariable(named="CI_POSTGRES",matches="true")
class PostgresMigrationContractTest {
    @Autowired JdbcTemplate jdbc;
    @Test void postgresUsesRealMigrationsAndDurableRetryPayload() {
        assertTrue(jdbc.queryForObject("SELECT version()",String.class).startsWith("PostgreSQL"));
        assertEquals(4,jdbc.queryForObject("SELECT count(*) FROM flyway_schema_history_comms WHERE success AND version IS NOT NULL",Integer.class));
        assertEquals("text",jdbc.queryForObject("SELECT data_type FROM information_schema.columns WHERE table_schema=current_schema() AND table_name='communication_attempts' AND column_name='retry_payload'",String.class));
        assertEquals(2,jdbc.queryForObject("""
                SELECT count(*) FROM information_schema.columns
                WHERE table_schema=current_schema() AND table_name='communication_attempts'
                  AND column_name IN ('recipient','recipient_masked') AND character_maximum_length=150
                """,Integer.class));
    }
}
