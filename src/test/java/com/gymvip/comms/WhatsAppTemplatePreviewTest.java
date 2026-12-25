package com.gymvip.comms;

import com.gymvip.comms.api.CommsController;
import com.gymvip.comms.api.CommsController.TemplatePreviewRequest;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class WhatsAppTemplatePreviewTest {

    private final CommsController controller = new CommsController(null, null);

    @Test
    void rendersParametersOnlyOnceAndPreservesMissingSlots() {
        var response = controller.previewTemplate(new TemplatePreviewRequest(
                "bienvenida_socio", List.of("Texto {{2}} $100", "MAR-000001")));
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        Map<?, ?> preview = (Map<?, ?>) response.getBody();
        assertThat(preview.get("previewText")).asString().contains("Texto {{2}} $100", "MAR-000001");

        var partial = controller.previewTemplate(new TemplatePreviewRequest("bienvenida_socio", List.of("Ejemplo")));
        assertThat(((Map<?, ?>) partial.getBody()).get("previewText")).asString().contains("{{2}}");
    }

    @Test
    void rejectsNullAndOversizedValues() {
        for (var values : List.of(Arrays.asList("Ejemplo", null), List.of("x".repeat(1025)))) {
            var response = controller.previewTemplate(new TemplatePreviewRequest("bienvenida_socio", values));
            assertThat(response.getStatusCode().value()).isEqualTo(400);
        }
    }
}
