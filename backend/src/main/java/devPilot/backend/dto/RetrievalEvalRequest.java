package devPilot.backend.dto;

import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;

public record RetrievalEvalRequest(
        @NotEmpty @Size(max = 200) List<@Valid Question> questions,
        @Min(1) @Max(20) Integer k) {

    public record Question(
            @NotBlank String question,
            @NotEmpty List<@NotBlank String> expectedFiles) {
    }
}
