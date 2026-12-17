package io.shipcheck.backend.modules.audio_cues;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.shipcheck.backend.modules.audio_cues.AudioLog.AudioEvents;
import io.shipcheck.backend.modules.audio_cues.AudioLog.Cue;
import io.shipcheck.backend.modules.audio_cues.AudioLog.VisualEvents;
import io.shipcheck.backend.modules.audio_cues.Rules.Analysis;
import io.shipcheck.backend.modules.audio_cues.Rules.CueStat;
import io.shipcheck.backend.modules.audio_cues.Rules.Finding;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.TreeMap;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * An independent, naive model of docs/audio-cues.md 4.2 to 4.7 against {@link Rules}: for every audio event it scans every
 * visual event (quadratic, written from the definitions with no index and no binary search), counts the classes with
 * plain loops and rebuilds the findings from the counts. The two must agree on the samples and on 400 random logs
 * whose events are dense enough to hit every edge of the window and of the sectors.
 */
@Tag("unit")
class RulesReferenceTest {

    private static final long WINDOW_MS = 200;

    /** What the reference says about one gameplay cue. */
    private record Reference(
            long n, long covered, long lost, long missed, int firstMissed, int firstLost, List<String> findings) {}

    private static boolean conveys(int audioDirection, int visualDirection) {
        if (visualDirection < 1 || visualDirection > 8) {
            return false;
        }
        int d = Math.abs(audioDirection - visualDirection);
        return Math.min(d, 8 - d) <= 1;
    }

    private static Reference reference(AudioLog log, int c, long permille) {
        Cue cue = log.cues().get(c);
        long window = (cue.windowMs() > 0 ? cue.windowMs() : WINDOW_MS) * 1000;
        long n = 0;
        long covered = 0;
        long lost = 0;
        long missed = 0;
        int firstMissed = -1;
        int firstLost = -1;
        for (int i = 0; i < log.audio().size; i++) {
            if (log.audio().cue[i] != c) {
                continue;
            }
            n++;
            boolean inTime = false;
            boolean says = false;
            for (int v = 0; v < log.visual().size; v++) {
                boolean alternative = false;
                for (int a : cue.alternatives()) {
                    alternative |= a == log.visual().visual[v];
                }
                if (!alternative || Math.abs(log.visual().time[v] - log.audio().time[i]) > window) {
                    continue;
                }
                inTime = true;
                says |= conveys(log.audio().direction[i], log.visual().direction[v]);
            }
            if (cue.alternatives().length == 0 || !inTime) {
                missed++;
                firstMissed = firstMissed < 0 ? i : firstMissed;
            } else if (cue.directional() && !says) {
                lost++;
                firstLost = firstLost < 0 ? i : firstLost;
            } else {
                covered++;
            }
        }
        List<String> findings = new ArrayList<>();
        if (cue.alternatives().length == 0) {
            findings.add("without_alternative");
        } else if (n == 0) {
            findings.add("not_exercised");
        } else {
            if (missed == n) {
                findings.add("never_covered:high");
            } else if (n >= 3 && missed >= 1 && missed * 1000 > permille * n) {
                findings.add("sometimes_missed:" + (missed * 2 > n ? "high" : "medium"));
            }
            if (cue.directional() && n >= 3 && lost >= 1 && lost * 1000 > permille * n) {
                findings.add("direction_lost:" + (lost * 2 > n ? "high" : "medium"));
            }
        }
        return new Reference(n, covered, lost, missed, firstMissed, firstLost, findings);
    }

    private static void assertSame(AudioLog log, long permille) throws InterruptedException {
        Model model = Model.of(log);
        Analysis analysis = Rules.analyze(log, model, new Thresholds((int) WINDOW_MS, (int) permille), () -> false);
        List<String> expected = new ArrayList<>();
        List<String> actual = new ArrayList<>();
        for (int c = 0; c < log.cues().size(); c++) {
            if (!log.cues().get(c).gameplay()) {
                continue;
            }
            Reference ref = reference(log, c, permille);
            CueStat stat = analysis.stats().get(c);
            assertEquals(ref.n(), stat.occurrences(), "n of cue " + c);
            assertEquals(ref.covered(), stat.covered(), "covered of cue " + c);
            assertEquals(ref.lost(), stat.directionLost(), "lost of cue " + c);
            assertEquals(ref.missed(), stat.missed(), "missed of cue " + c);
            assertEquals(ref.n(), stat.covered() + stat.directionLost() + stat.missed(), "the three classes add up");
            for (String finding : ref.findings()) {
                expected.add(c + ":" + finding);
            }
            for (Finding finding : analysis.findings()) {
                if (finding.params().get("cueId").equals(log.cues().get(c).id())) {
                    String code = finding.code().substring("audio_cues.cue_".length());
                    String suffix = code.equals("never_covered") || code.equals("sometimes_missed") || code.equals("direction_lost")
                            ? ":" + finding.severity().name().toLowerCase()
                            : "";
                    actual.add(c + ":" + code + suffix);
                    if (code.startsWith("never") || code.startsWith("some")) {
                        assertEquals((long) ref.firstMissed(), finding.params().get("firstOccurrenceIndex"));
                    }
                    if (code.startsWith("direction")) {
                        assertEquals((long) ref.firstLost(), finding.params().get("firstOccurrenceIndex"));
                    }
                }
            }
        }
        assertEquals(new TreeMap<String, Integer>(count(expected)), new TreeMap<String, Integer>(count(actual)));
    }

    private static java.util.Map<String, Integer> count(List<String> items) {
        java.util.Map<String, Integer> counts = new java.util.HashMap<>();
        for (String item : items) {
            counts.merge(item, 1, Integer::sum);
        }
        return counts;
    }

    @Test
    void givenTheSampleLogs_whenAnalyzed_thenTheReferenceAgrees() throws Exception {
        assertSame(SampleAudioLogsTest.parsed(SampleAudioLogs.complete()), 0);
        assertSame(SampleAudioLogsTest.parsed(SampleAudioLogs.broken()), 0);
        assertSame(SampleAudioLogsTest.parsed(SampleAudioLogs.broken()), 500);
    }

    /** A random log: 1 to 6 cues (some flavor, some with no alternative, some directional), 1 to 4 visuals, dense events. */
    private static AudioLog random(Random random) {
        int visuals = 1 + random.nextInt(4);
        List<String> ids = new ArrayList<>();
        for (int v = 0; v < visuals; v++) {
            ids.add("v" + v);
        }
        int count = 1 + random.nextInt(6);
        List<Cue> cues = new ArrayList<>();
        for (int c = 0; c < count; c++) {
            int alternatives = random.nextInt(4) == 0 ? 0 : 1 + random.nextInt(Math.min(2, visuals));
            int[] chosen = new int[alternatives];
            for (int a = 0; a < alternatives; a++) {
                chosen[a] = (c + a) % visuals;
            }
            cues.add(new Cue("c" + c, random.nextInt(5) != 0, random.nextBoolean(), random.nextInt(3) == 0 ? 100 + random.nextInt(300) : 0, chosen));
        }
        AudioEvents audio = new AudioEvents();
        int audioCount = random.nextInt(40);
        audio.allocate(audioCount);
        long t = 1_000_000;
        for (int i = 0; i < audioCount; i++) {
            t += random.nextInt(4) == 0 ? 0 : 50_000L * random.nextInt(8);
            int c = random.nextInt(count);
            audio.add(t, c, cues.get(c).directional() ? 1 + random.nextInt(8) : random.nextInt(9));
        }
        VisualEvents visual = new VisualEvents();
        int visualCount = random.nextInt(60);
        visual.allocate(visualCount);
        long u = 1_000_000;
        for (int i = 0; i < visualCount; i++) {
            u += random.nextInt(4) == 0 ? 0 : 25_000L * random.nextInt(10);
            visual.add(u, random.nextInt(visuals), random.nextInt(9));
        }
        return new AudioLog(null, null, null, cues, ids, audio, visual);
    }

    @Test
    void givenFourHundredRandomLogs_whenAnalyzed_thenTheNaiveModelAgreesOnEveryCountAndFinding() throws Exception {
        Random random = new Random(20261217L);
        for (int i = 0; i < 400; i++) {
            AudioLog log = random(random);
            assertSame(log, i % 3 == 0 ? 0 : i % 3 == 1 ? 250 : 600);
        }
    }
}
