package io.shipcheck.backend.modules.input_sequence;

import io.shipcheck.backend.module.EnrichmentInput;
import io.shipcheck.backend.module.ReportFact;
import io.shipcheck.backend.module.ReportPrompt;
import io.shipcheck.backend.module.StoredFinding;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * The question of the AI summary of Input Sequence (docs/input-sequence.md, section 6): an instruction that is a constant
 * of this class, and at most 29 facts built from the stored result document and findings, never from a file, in the
 * order in which the renderer of the AI service drops them when it has to (the last ones first): {@code input},
 * {@code thresholds}, {@code omitted}, {@code control1} to {@code control10}, {@code finding1} to {@code finding16}.
 * Each value is cut at 360 characters here, so the worst case is about 11400 characters of JSON, below the 12000 of the
 * service's data block; the renderer remains the guarantee and says when it had to drop facts.
 *
 * <p>The last field of a fact is the one that loses characters when a value is cut: the path ({@code file},
 * {@code path}) or the profile labels of {@code input}. Every other field is bounded (the longest is a {@code sequencePointer},
 * 128 characters), so a long path can never push a param out of its fact. Paths, labels, device ids and control names are file-derived text: fact values only, never
 * part of the instruction. The class is pure: the same input gives the same prompt, in no locale, clock or randomness.
 */
final class ReportFacts {

    static final String INSTRUCTION_ID = "input_sequence.report/1";

    /** The text of docs/input-sequence.md, section 6; {@code INSTRUCTION_ID} changes whenever it does. */
    static final String INSTRUCTION = "You are helping a game developer read the result of an input check."
            + " The data block holds the facts of one check of recorded controller, keyboard and mouse input: the number"
            + " of recordings, the thresholds in force, up to 10 controls with their measurements and up to 16 findings,"
            + " each with a severity, a code and a path."
            + " Write a short report in plain text, at most 250 words."
            + " First, one sentence on whether the controls look ready to ship."
            + " Then, for each kind of problem, an estimate of how much it changes the way the game feels to a player"
            + " (high, medium or low) with a one-line reason."
            + " Then, for each kind of problem, a suggested change to the input settings (a dead zone, a curve, a mapping);"
            + " you may name a setting but you must not give a command or a code."
            + " Use only the facts given. If they are not enough to judge something, say so."
            + " Do not invent device or control names.";

    static final int MAX_VALUE_CHARS = 360;
    static final int MAX_CONTROLS = 10;
    static final int MAX_FINDINGS = 16;
    static final int MAX_PROFILES = 3;

    /** The thresholds in the order of the table of docs/input-sequence.md 4.7. */
    private static final List<String> THRESHOLDS = List.of(
            "maxDeadZonePermille",
            "severeDeadZonePermille",
            "restNoisePermille",
            "maxAsymmetryPermille",
            "maxAxisGapPermille",
            "maxDeadZoneGapPermille",
            "maxResponseMs",
            "maxUnansweredPermille");

    private ReportFacts() {}

    static ReportPrompt prompt(EnrichmentInput input) {
        Map<String, Object> result = input.result();
        List<Map<?, ?>> sequences = maps(result.get("sequences"));
        List<ReportFact> facts = new ArrayList<>();
        facts.add(fact("input", inputLine(result, sequences)));
        if (result.get("thresholds") instanceof Map<?, ?> thresholds) {
            facts.add(fact("thresholds", thresholdsLine(thresholds)));
        }
        List<StoredFinding> findings = input.findings().stream().sorted(BY_IMPORTANCE).toList();
        List<Described> controls = controls(sequences, input.findings());
        facts.add(fact(
                "omitted",
                "findings=" + Math.max(0, findings.size() - MAX_FINDINGS) + " controls="
                        + Math.max(0, controls.size() - MAX_CONTROLS)));
        for (int i = 0; i < Math.min(MAX_CONTROLS, controls.size()); i++) {
            facts.add(fact("control" + (i + 1), controls.get(i).text()));
        }
        for (int i = 0; i < Math.min(MAX_FINDINGS, findings.size()); i++) {
            facts.add(fact("finding" + (i + 1), finding(findings.get(i))));
        }
        return new ReportPrompt(INSTRUCTION_ID, INSTRUCTION, facts);
    }

    // ---- the facts -------------------------------------------------------------------------------

    /**
     * {@code sequences=<analyzed>/<total> invalid=N empty=N kinds=a,b events=N applied=N maxDurationMs=N profiles=x,y,z}:
     * the profile labels (sorted, at most three) are last, so they are what a cut removes.
     */
    private static String inputLine(Map<String, Object> result, List<Map<?, ?>> sequences) {
        long invalid = 0;
        long empty = 0;
        long events = 0;
        long applied = 0;
        long longest = 0;
        TreeSet<String> kinds = new TreeSet<>(Discovery::compare);
        TreeSet<String> profiles = new TreeSet<>(Discovery::compare);
        for (Map<?, ?> sequence : sequences) {
            String state = text(sequence.get("state"));
            invalid += state.equals("invalid") ? 1 : 0;
            empty += state.equals("empty") ? 1 : 0;
            events += count(sequence.get("events"));
            applied += count(sequence.get("applied"));
            longest = Math.max(longest, count(sequence.get("durationMs")));
            for (Map<?, ?> device : maps(sequence.get("devices"))) {
                kinds.add(text(device.get("kind")));
            }
            if (sequence.get("recording") instanceof Map<?, ?> recording && recording.get("profile") != null) {
                profiles.add(text(recording.get("profile")));
            }
        }
        StringBuilder line = new StringBuilder("sequences=")
                .append(count(result.get("sequencesAnalyzed")))
                .append('/')
                .append(count(result.get("sequencesTotal")))
                .append(" invalid=")
                .append(invalid)
                .append(" empty=")
                .append(empty)
                .append(" kinds=")
                .append(String.join(",", kinds))
                .append(" events=")
                .append(events)
                .append(" applied=")
                .append(applied)
                .append(" maxDurationMs=")
                .append(longest);
        if (!profiles.isEmpty()) {
            line.append(" profiles=");
            int shown = 0;
            for (String profile : profiles) {
                if (shown == MAX_PROFILES) {
                    break;
                }
                line.append(shown++ == 0 ? "" : ",").append(profile);
            }
        }
        return line.toString();
    }

    private static String thresholdsLine(Map<?, ?> thresholds) {
        StringBuilder line = new StringBuilder();
        for (String name : THRESHOLDS) {
            if (thresholds.get(name) == null) {
                continue;
            }
            line.append(line.length() == 0 ? "" : " ").append(name).append('=').append(text(thresholds.get(name)));
        }
        return line.toString();
    }

    /** A control of the document with its number of findings (the sort key) and the fact's value. */
    private record Described(long findings, String path, String device, String control, String text) {}

    /**
     * The described controls of the recordings that were read: the ones with findings first (the most findings first),
     * then the rest, ties by path, device id and control name.
     */
    private static List<Described> controls(List<Map<?, ?>> sequences, List<StoredFinding> findings) {
        Map<String, Long> perControl = new HashMap<>();
        for (StoredFinding finding : findings) {
            if (finding.path() != null
                    && finding.params().get("deviceId") != null
                    && finding.params().get("controlName") != null) {
                perControl.merge(
                        key(finding.path(), text(finding.params().get("deviceId")), text(finding.params().get("controlName"))),
                        1L,
                        Long::sum);
            }
        }
        List<Described> controls = new ArrayList<>();
        for (Map<?, ?> sequence : sequences) {
            String path = text(sequence.get("path"));
            for (Map<?, ?> control : maps(sequence.get("controls"))) {
                String device = text(control.get("device"));
                String name = text(control.get("control"));
                controls.add(new Described(
                        perControl.getOrDefault(key(path, device, name), 0L), path, device, name, controlLine(control, path)));
            }
        }
        controls.sort(Comparator.<Described>comparingLong(Described::findings)
                .reversed()
                .thenComparing(Described::path, Discovery::compare)
                .thenComparing(Described::device, Discovery::compare)
                .thenComparing(Described::control, Discovery::compare));
        return controls;
    }

    private static String key(String path, String device, String control) {
        return path + '\u0000' + device + '\u0000' + control;
    }

    /** {@code device=... control=... type=... dz=... reach=... steady=... p50Ms=... p95Ms=... unanswered/onsets=a/b file=...}. */
    private static String controlLine(Map<?, ?> control, String path) {
        StringBuilder line = new StringBuilder("device=")
                .append(text(control.get("device")))
                .append(" control=")
                .append(text(control.get("control")))
                .append(" type=")
                .append(text(control.get("type")));
        if (control.get("deadZonePermille") != null) {
            line.append(" dz=").append(text(control.get("deadZonePermille")));
        }
        if (control.get("reachPositivePermille") != null) {
            line.append(" reach=").append(text(control.get("reachPositivePermille")));
            if (control.get("reachNegativePermille") != null) {
                line.append('/').append(text(control.get("reachNegativePermille")));
            }
        }
        if (control.get("steadySamples") != null) {
            line.append(" steady=").append(text(control.get("steadySamples")));
        }
        if (control.get("response") instanceof Map<?, ?> response) {
            if (response.get("p50Ms") != null) {
                line.append(" p50Ms=").append(text(response.get("p50Ms")));
            }
            if (response.get("p95Ms") != null) {
                line.append(" p95Ms=").append(text(response.get("p95Ms")));
            }
            line.append(" unanswered/onsets=")
                    .append(text(response.get("unanswered")))
                    .append('/')
                    .append(text(response.get("onsets")));
        }
        return line.append(" file=").append(path).toString();
    }

    /** The most severe first, then code, path (none first), line (none first) and the params as text: a total order. */
    private static final Comparator<StoredFinding> BY_IMPORTANCE = Comparator.<StoredFinding>comparingInt(
                    finding -> -finding.severity().rank())
            .thenComparing(StoredFinding::code)
            .thenComparing(StoredFinding::path, Comparator.nullsFirst(Discovery::compare))
            .thenComparing(StoredFinding::line, Comparator.nullsFirst(Comparator.naturalOrder()))
            .thenComparing(ReportFacts::params);

    /** {@code severity=high code=... name=value ... path=...}: the params in the alphabetical order of their names, the path last. */
    private static String finding(StoredFinding finding) {
        StringBuilder line = new StringBuilder("severity=")
                .append(finding.severity().wire())
                .append(" code=")
                .append(finding.code());
        String params = params(finding);
        if (!params.isEmpty()) {
            line.append(' ').append(params);
        }
        if (finding.path() != null) {
            line.append(" path=").append(finding.path());
        }
        return line.toString();
    }

    private static String params(StoredFinding finding) {
        StringBuilder line = new StringBuilder();
        for (Map.Entry<String, Object> param : new TreeMap<>(finding.params()).entrySet()) {
            if (param.getValue() == null) {
                continue;
            }
            line.append(line.length() == 0 ? "" : " ").append(param.getKey()).append('=').append(text(param.getValue()));
        }
        return line.toString();
    }

    // ---- small helpers -----------------------------------------------------------------------------

    private static ReportFact fact(String label, String value) {
        return new ReportFact(label, cut(value));
    }

    /** At most {@link #MAX_VALUE_CHARS} characters (code points), never half of a surrogate pair. */
    static String cut(String value) {
        if (value.codePointCount(0, value.length()) <= MAX_VALUE_CHARS) {
            return value;
        }
        return value.substring(0, value.offsetByCodePoints(0, MAX_VALUE_CHARS));
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    /** A count of the document: a whole number, and 0 for anything else. */
    private static long count(Object value) {
        return value instanceof Number number ? number.longValue() : 0;
    }

    private static List<Map<?, ?>> maps(Object value) {
        List<Map<?, ?>> maps = new ArrayList<>();
        if (value instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> map) {
                    maps.add(map);
                }
            }
        }
        return maps;
    }
}
