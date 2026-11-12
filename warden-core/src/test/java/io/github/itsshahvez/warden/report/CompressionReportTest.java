package io.github.itsshahvez.warden.report;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itsshahvez.warden.compress.TokenCounter;
import io.github.itsshahvez.warden.model.Verdict;
import io.github.itsshahvez.warden.runner.TestFailure;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Prints the measured raw vs fix-pack token counts for the bundled Spring Boot samples. The only
 * assertion is that the fix-pack is smaller; the numbers are whatever the code produces today.
 */
class CompressionReportTest {

    @Test
    void printsRawVersusFixPackTokens() throws Exception {
        List<TestFailure> failures = FixPackRendererTest.sampleFailures();
        Evidence ev = Evidence.build(Verdict.clean(), FixPackRendererTest.failed(List.of(), failures));

        String fixPack = FixPackRenderer.fixPack(ev, 1, 3, 2);
        int raw = ev.rawTokens();
        int compressed = TokenCounter.count(fixPack);

        System.out.printf("[warden compression] samples: %d failing tests, raw: %d tokens, fix-pack: %d tokens (%.1f%% of raw), stripped frames: %d%n",
                failures.size(), raw, compressed, 100.0 * compressed / raw, ev.strippedFrames());
        assertThat(compressed).isLessThan(raw);
    }
}
