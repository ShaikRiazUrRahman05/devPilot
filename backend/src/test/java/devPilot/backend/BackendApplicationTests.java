package devPilot.backend;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * Starts the full application against a real Postgres + pgvector database
 * (docker compose locally, a service container in CI). No AI or GitHub calls are made at startup.
 */
@SpringBootTest(properties = {
        "GITHUB_CLIENT_ID=test-client-id",
        "GITHUB_CLIENT_SECRET=test-client-secret",
        "spring.profiles.active=ollama"
})
class BackendApplicationTests {

    @Test
    void contextLoads() {
    }
}
