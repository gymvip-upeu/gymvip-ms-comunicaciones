package com.gymvip.comms;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.junit.jupiter.api.Assertions.*;

class RetryPayloadMigrationTest {
    @Test void additiveV3SupportsH2AndPreservesLegacyRowsWithoutInventingPayload() {
        var dataSource = new DriverManagerDataSource("jdbc:h2:mem:migration_retry;MODE=PostgreSQL;DB_CLOSE_DELAY=-1", "sa", "");
        var jdbc = new JdbcTemplate(dataSource);
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V1__initial_communication_attempts.sql"))
                .execute(dataSource);
        jdbc.update("""
                insert into communication_attempts(id, request_id, channel, recipient, recipient_masked, status,
                created_at, updated_at) values (random_uuid(), 'legacy', 'EMAIL', 'a@example.test', '***', 'FALLIDO', current_timestamp, current_timestamp)
                """);
        var migration = new ResourceDatabasePopulator(new ClassPathResource("db/migration/V3__persist_retry_payload.sql"));
        migration.execute(dataSource);
        migration.execute(dataSource);
        assertEquals(1, jdbc.queryForObject("select count(*) from communication_attempts where request_id='legacy' and retry_payload is null", Integer.class));
        jdbc.update("update communication_attempts set retry_payload=? where request_id='legacy'", "{\"fixture\":true}");
        assertEquals("{\"fixture\":true}", jdbc.queryForObject("select retry_payload from communication_attempts where request_id='legacy'", String.class));
    }
}
