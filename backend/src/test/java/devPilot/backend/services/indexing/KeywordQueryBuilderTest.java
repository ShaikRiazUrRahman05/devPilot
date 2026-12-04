package devPilot.backend.services.indexing;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class KeywordQueryBuilderTest {

    @Test
    void dropsStopWordsAndJoinsTermsWithOr() {
        assertThat(KeywordQueryBuilder.build("Where is the rate limiter?"))
                .isEqualTo("rate | limiter");
    }

    @Test
    void splitsCamelCaseAndSnakeCaseIdentifiers() {
        assertThat(KeywordQueryBuilder.build("getRepoTree"))
                .isEqualTo("getrepotree | get | repo | tree");
        assertThat(KeywordQueryBuilder.build("max_file_bytes"))
                .isEqualTo("maxfilebytes | max | bytes");
    }

    @Test
    void stripsTsqueryOperatorsSoInputCannotInject() {
        String q = KeywordQueryBuilder.build("token' & !secret | (drop) <-> :*");
        assertThat(q).isEqualTo("token | secret | drop");
        assertThat(q).doesNotContain("'", "&", "!", "(", ")", "<", ":");
    }

    @Test
    void emptyOrNullQuestionGivesEmptyQuery() {
        assertThat(KeywordQueryBuilder.build(null)).isEmpty();
        assertThat(KeywordQueryBuilder.build("how is it?")).isEmpty();
    }

    @Test
    void capsTheNumberOfTerms() {
        String many = java.util.stream.IntStream.range(0, 100).mapToObj(i -> "term" + i)
                .collect(java.util.stream.Collectors.joining(" "));
        assertThat(KeywordQueryBuilder.build(many).split(" \\| ")).hasSize(24);
    }
}
