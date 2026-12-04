package devPilot.backend.services.indexing;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class CodeFileFilterTest {

    private static final long MAX = 100_000;
    private final CodeFileFilter filter = new CodeFileFilter();

    @ParameterizedTest
    @ValueSource(strings = {
            "src/Main.java", "app/page.tsx", "server/app.py", "cmd/main.go", "lib.rs", "README.md",
            "docker-compose.yml", "Dockerfile", "backend/Makefile", "db/schema.sql", "styles/site.scss"
    })
    void acceptsSourceAndConfigFiles(String path) {
        assertThat(filter.isEligible(path, 1_000, MAX)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "node_modules/react/index.js", "client/.next/server/page.js", "backend/target/App.class",
            "dist/bundle.js", "vendor/lib/x.php", "package-lock.json", "yarn.lock", ".env",
            "logo.png", "archive.zip", "LICENSE", ""
    })
    void rejectsGeneratedVendoredBinaryAndHiddenFiles(String path) {
        assertThat(filter.isEligible(path, 1_000, MAX)).isFalse();
    }

    @Test
    void rejectsNullPath() {
        assertThat(filter.isEligible(null, 10, MAX)).isFalse();
    }

    @Test
    void rejectsFilesOverTheSizeLimit() {
        assertThat(filter.isEligible("src/Big.java", MAX + 1, MAX)).isFalse();
        assertThat(filter.isEligible("src/Ok.java", MAX, MAX)).isTrue();
    }

    @Test
    void normalisesWindowsSeparators() {
        assertThat(filter.isEligible("node_modules\\lib\\a.js", 10, MAX)).isFalse();
        assertThat(filter.isEligible("src\\Main.java", 10, MAX)).isTrue();
    }

    @ParameterizedTest
    @CsvSource({
            "src/Main.java, java",
            "app/Page.TSX, tsx",
            "Dockerfile, dockerfile",
            "build/Makefile, makefile",
            "LICENSE, text"
    })
    void detectsLanguageFromExtension(String path, String expected) {
        assertThat(filter.detectLanguage(path)).isEqualTo(expected);
    }
}
