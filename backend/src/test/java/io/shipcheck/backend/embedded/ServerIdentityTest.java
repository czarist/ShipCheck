package io.shipcheck.backend.embedded;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.shipcheck.backend.embedded.ServerIdentity.Verdict;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Whether the process that a pid file names is the server of this folder: only proof makes it ours. */
@Tag("unit")
class ServerIdentityTest {

    private static final Path CLUSTER = Path.of("/home/u/.local/share/ShipCheck/data/postgres/data");
    private static final long STARTED = 1797348575L;
    private static final PostmasterPid FILE = new PostmasterPid(4242, CLUSTER.toString(), 54321, STARTED);

    private static ProcessTable.Details process(String command, List<String> arguments, Optional<Instant> start, Optional<Path> cwd) {
        return new ProcessTable.Details(command, arguments, start, cwd);
    }

    private static Optional<Instant> at(long epoch) {
        return Optional.of(Instant.ofEpochSecond(epoch));
    }

    @Test
    void givenPostgresOnThisFolderStartedWhenTheFileSays_whenJudged_thenItIsOurs() {
        assertEquals(
                Verdict.OURS,
                ServerIdentity.judge(FILE, CLUSTER, process("/usr/lib/postgresql/19/bin/postgres", List.of("-D", CLUSTER.toString()), at(STARTED + 1), Optional.empty())));
    }

    @Test
    void givenThreeWaysToNameTheFolder_whenJudged_thenEachIsEnough() {
        assertEquals(Verdict.OURS, ServerIdentity.judge(FILE, CLUSTER, process("postgres", List.of("-D" + CLUSTER), at(STARTED), Optional.empty())));
        assertEquals(Verdict.OURS, ServerIdentity.judge(FILE, CLUSTER, process("postgres", List.of("--pgdata=" + CLUSTER), at(STARTED), Optional.empty())));
        assertEquals(Verdict.OURS, ServerIdentity.judge(FILE, CLUSTER, process("postgres", List.of("-c", "x=1"), at(STARTED), Optional.of(CLUSTER))));
        assertEquals(Verdict.OURS, ServerIdentity.judge(FILE, CLUSTER, process("C:/pg/bin/postgres.exe", List.of("-D", CLUSTER.toString()), at(STARTED), Optional.empty())));
    }

    @Test
    void givenAnotherProgram_whenJudged_thenItIsNotOurs() {
        assertEquals(Verdict.NOT_OURS, ServerIdentity.judge(FILE, CLUSTER, process("/usr/bin/firefox", List.of("-D", CLUSTER.toString()), at(STARTED), Optional.of(CLUSTER))));
        assertEquals(Verdict.NOT_OURS, ServerIdentity.judge(FILE, CLUSTER, process("", List.of(), Optional.empty(), Optional.empty())));
    }

    @Test
    void givenAPostgresOfAnotherFolder_whenJudged_thenItIsNotOurs() {
        Path other = Path.of("/somewhere/else/data");

        assertEquals(Verdict.NOT_OURS, ServerIdentity.judge(FILE, CLUSTER, process("postgres", List.of("-D", other.toString()), at(STARTED), Optional.empty())));
        assertEquals(Verdict.NOT_OURS, ServerIdentity.judge(FILE, CLUSTER, process("postgres", List.of(), at(STARTED), Optional.of(other))));
        assertEquals(Verdict.NOT_OURS, ServerIdentity.judge(FILE, CLUSTER, process("postgres", List.of("-D", other.toString()), Optional.empty(), Optional.of(CLUSTER))),
                "an argument that names another folder is not made right by a working directory that matches");
    }

    @Test
    void givenAPidFileOfAnotherFolder_whenJudged_thenItIsNotOursWhateverTheProcessIs() {
        PostmasterPid copied = new PostmasterPid(4242, "/a/copy/of/the/folder", 54321, STARTED);

        assertEquals(Verdict.NOT_OURS, ServerIdentity.judge(copied, CLUSTER, process("postgres", List.of("-D", CLUSTER.toString()), at(STARTED), Optional.of(CLUSTER))));
    }

    @Test
    void givenATimeThatIsFarOff_whenJudged_thenItIsUnprovenAndNeverStoppedOrDeleted() {
        assertEquals(Verdict.UNPROVEN, ServerIdentity.judge(FILE, CLUSTER, process("postgres", List.of("-D", CLUSTER.toString()), at(STARTED + 61), Optional.empty())));
        assertEquals(Verdict.OURS, ServerIdentity.judge(FILE, CLUSTER, process("postgres", List.of("-D", CLUSTER.toString()), at(STARTED + 17), Optional.empty())),
                "the system's boot time is off by up to 17 s in a container (seen): that is no proof either way");
        assertEquals(Verdict.UNPROVEN, ServerIdentity.judge(FILE, CLUSTER, process("postgres", List.of("-D", CLUSTER.toString()), at(STARTED - 86_400), Optional.empty())));
    }

    @Test
    void givenNoTimeOrNoFolderKnown_whenJudged_thenItIsUnproven() {
        assertEquals(Verdict.UNPROVEN, ServerIdentity.judge(FILE, CLUSTER, process("postgres", List.of("-D", CLUSTER.toString()), Optional.empty(), Optional.empty())));
        assertEquals(Verdict.UNPROVEN, ServerIdentity.judge(FILE, CLUSTER, process("postgres", List.of(), at(STARTED), Optional.empty())));
        assertEquals(Verdict.UNPROVEN, ServerIdentity.judge(new PostmasterPid(4242, CLUSTER.toString(), 1, -1), CLUSTER,
                process("postgres", List.of("-D", CLUSTER.toString()), at(STARTED), Optional.empty())), "a pid file with no start time proves nothing");
    }

    @Test
    void givenNoProcess_whenJudged_thenItIsNotOurs() {
        assertEquals(Verdict.NOT_OURS, ServerIdentity.judge(FILE, CLUSTER, Optional.empty()));
    }

    @Test
    void givenAFolderNameThatIsNotAPath_whenJudged_thenItIsJustNotTheFolder() {
        assertEquals(Verdict.NOT_OURS, ServerIdentity.judge(FILE, CLUSTER, process("postgres", List.of("-D", "bad\0path"), at(STARTED), Optional.empty())));
    }
}
