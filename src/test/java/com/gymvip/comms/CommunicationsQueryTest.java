package com.gymvip.comms;

import com.gymvip.comms.domain.ChannelType;
import com.gymvip.comms.domain.CommunicationAttempt;
import com.gymvip.comms.infrastructure.CommunicationAttemptRepository;
import com.gymvip.comms.domain.CommunicationStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDateTime;
import java.util.UUID;

import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class CommunicationsQueryTest {

    @Value("${comms.service-token}")
    private String serviceKey;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private CommunicationAttemptRepository repository;

    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        repository.deleteAll();
    }

    @Test
    @DisplayName("GET y HEAD / deben responder 200 UP públicamente sin exponer secretos")
    void testRootProbePublicAndMinimal() throws Exception {
        mockMvc.perform(get("/"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.service", is("gymvip-comunicaciones")))
                .andExpect(jsonPath("$.status", is("UP")));

        mockMvc.perform(head("/"))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("GET /api/v1/communications sin X-Service-Key debe responder 401 Unauthorized")
    void testListCommunicationsUnauthorizedWithoutKey() throws Exception {
        mockMvc.perform(get("/api/v1/communications"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status", is(401)))
                .andExpect(jsonPath("$.error", is("Unauthorized")));
    }

    @Test
    @DisplayName("GET /api/v1/communications con X-Service-Key inválida debe responder 401 Unauthorized")
    void testListCommunicationsUnauthorizedWithInvalidKey() throws Exception {
        mockMvc.perform(get("/api/v1/communications")
                        .header("X-Service-Key", "invalid-fake-service-key-99999"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status", is(401)))
                .andExpect(jsonPath("$.error", is("Unauthorized")));
    }

    @Test
    @DisplayName("GET /api/v1/communications con X-Service-Key debe listar intentos con filtros y paginación (HU-18 T06 / T10)")
    void testListCommunicationsWithFilters() throws Exception {
        CommunicationAttempt c1 = new CommunicationAttempt(
                UUID.randomUUID(), "REQ-01", ChannelType.WHATSAPP, "+51987654321",
                UUID.randomUUID(), "Juan Perez", UUID.randomUUID(), "recordatorio_vencimiento", "summary"
        );
        c1.setStatus(CommunicationStatus.ENTREGADO);
        repository.save(c1);

        CommunicationAttempt c2 = new CommunicationAttempt(
                UUID.randomUUID(), "REQ-02", ChannelType.WHATSAPP, "+51912345678",
                UUID.randomUUID(), "Maria Rojas", UUID.randomUUID(), "aviso_vencido", "summary"
        );
        c2.setStatus(CommunicationStatus.FALLIDO);
        c2.setErrorMessage("Error de red simulado");
        repository.save(c2);

        // Sin filtros con clave de servicio válida: retorna 2 elementos
        mockMvc.perform(get("/api/v1/communications")
                        .header("X-Service-Key", serviceKey))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements", is(2)))
                .andExpect(jsonPath("$.content", hasSize(2)));

        // Filtro por status=FALLIDO: retorna 1 elemento
        mockMvc.perform(get("/api/v1/communications")
                        .header("X-Service-Key", serviceKey)
                        .param("status", "FALLIDO"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements", is(1)))
                .andExpect(jsonPath("$.content[0].clientName", is("Maria Rojas")));

        // Filtro por búsqueda search=Juan
        mockMvc.perform(get("/api/v1/communications")
                        .header("X-Service-Key", serviceKey)
                        .param("search", "Juan"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements", is(1)))
                .andExpect(jsonPath("$.content[0].clientName", is("Juan Perez")));
    }

    @Test
    void ordersPagesByMostRecentAttemptAndBreaksDateTiesById() throws Exception {
        var older = UUID.fromString("00000000-0000-0000-0000-000000000003");
        var lower = UUID.fromString("00000000-0000-0000-0000-000000000001");
        var higher = UUID.fromString("00000000-0000-0000-0000-000000000002");
        for (UUID id : new UUID[]{older, higher, lower}) {
            repository.saveAndFlush(new CommunicationAttempt(id, id.toString(), ChannelType.APP,
                    "+51987654321", null, "Prueba", null, "aviso", "summary"));
            var createdAt = LocalDateTime.of(2026, 12, 24, 12, 0).plusDays(id.equals(older) ? 0 : 1);
            jdbc.update("UPDATE communication_attempts SET created_at = ? WHERE id = ?", createdAt, id);
        }

        var expectedOrder = new UUID[]{higher, lower, older};
        for (int page = 0; page < expectedOrder.length; page++) {
            mockMvc.perform(get("/api/v1/communications").header("X-Service-Key", serviceKey)
                            .param("page", String.valueOf(page)).param("size", "1"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.totalElements", is(3)))
                    .andExpect(jsonPath("$.content[0].id", is(expectedOrder[page].toString())));
        }
    }

    @Test
    void rejectsInvalidFiltersAndTreatsSearchAsLiteral() throws Exception {
        repository.save(new CommunicationAttempt(UUID.randomUUID(), "REQ-LITERAL", ChannelType.APP,
                "+51987654321", UUID.randomUUID(), "Socio de prueba", null, "aviso", "summary"));

        for (String filter : new String[]{"status", "channel"}) {
            mockMvc.perform(get("/api/v1/communications").header("X-Service-Key", serviceKey)
                            .param(filter, "no-existe"))
                    .andExpect(status().isBadRequest());
        }
        mockMvc.perform(get("/api/v1/communications").header("X-Service-Key", serviceKey)
                        .param("search", "%"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements", is(0)));
    }
}
