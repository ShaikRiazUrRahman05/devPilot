package devPilot.backend.exceptions;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

class GlobalExceptionHandlerTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    @Test
    void unexpectedErrorsDoNotLeakInternalDetails() {
        ResponseEntity<Map<String, Object>> res =
                handler.handleGeneric(new IllegalStateException("password authentication failed for user postgres"));

        assertThat(res.getStatusCode().value()).isEqualTo(500);
        assertThat(String.valueOf(res.getBody().get("message"))).doesNotContain("password", "postgres");
    }

    @Test
    void knownErrorsKeepTheirMessageAndStatus() {
        assertThat(handler.handleNotFound(new NotFoundException("Repository not found")).getStatusCode().value())
                .isEqualTo(404);
        ResponseEntity<Map<String, Object>> bad = handler.handleBadRequest(new BadRequestException("Already indexing"));
        assertThat(bad.getStatusCode().value()).isEqualTo(400);
        assertThat(bad.getBody()).containsEntry("message", "Already indexing").containsKeys("status", "timestamp");
    }

    @Test
    void nullMessageIsReplacedWithReasonPhrase() {
        ResponseEntity<Map<String, Object>> res = handler.handleUnauthorized(new UnauthorizedException(null));
        assertThat(res.getBody()).containsEntry("message", "Unauthorized");
    }
}
