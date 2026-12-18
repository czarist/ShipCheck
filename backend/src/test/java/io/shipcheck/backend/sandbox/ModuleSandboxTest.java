package io.shipcheck.backend.sandbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.engine.generic.GenericEngineAdapter;
import io.shipcheck.backend.sandbox.SandboxScanner.Group;
import io.shipcheck.backend.sandbox.SandboxScanner.Layer;
import io.shipcheck.backend.sandbox.SandboxScanner.Violation;
import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.constant.ClassDesc;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The sandbox of docs/module-interface.md: the compiled classes of {@code io.shipcheck.backend.modules} and
 * {@code io.shipcheck.backend.engine} reference nothing forbidden. The scanner is tested itself, because one
 * that finds nothing cannot be told from one that scans nothing: a deliberately bad fixture class is scanned
 * and must give a violation for every item of every group, a clean one must give none, and the production
 * scan must have visited at least the {@code generic} adapter.
 */
@Tag("unit")
class ModuleSandboxTest {

    private static final String FIXTURE_PACKAGE = "io/shipcheck/backend/sandbox/fixture/";

    // ---- the production scan -------------------------------------------------------------------

    @Test
    void givenTheCompiledModulesAndEngines_whenScanned_thenNothingForbiddenIsReferenced() throws Exception {
        Path classes = root(GenericEngineAdapter.class);
        Path modules = classes.resolve("io/shipcheck/backend/modules");
        Path engines = classes.resolve("io/shipcheck/backend/engine");

        List<Violation> found = new java.util.ArrayList<>();
        found.addAll(SandboxScanner.scanTree(classes, modules, name -> Layer.module(segment(name, "modules/"))));
        found.addAll(SandboxScanner.scanTree(classes, engines, name -> Layer.engine(segment(name, "engine/"))));

        assertEquals(List.of(), found);
    }

    @Test
    void givenTheScanOfTheEnginePackage_whenItsClassesAreListed_thenItVisitsAtLeastTheGenericAdapter() throws Exception {
        Path classes = root(GenericEngineAdapter.class);

        List<String> visited = SandboxScanner.classFiles(classes.resolve("io/shipcheck/backend/engine")).stream()
                .map(file -> classes.relativize(file).toString().replace('\\', '/'))
                .toList();

        assertTrue(visited.contains("io/shipcheck/backend/engine/generic/GenericEngineAdapter.class"), visited.toString());
    }

    @Test
    void givenTheScanOfTheModulesPackage_whenItsClassesAreListed_thenItVisitsTheBuildIntegrityModuleAndItsHelpers() throws Exception {
        Path classes = root(GenericEngineAdapter.class);

        List<String> visited = SandboxScanner.classFiles(classes.resolve("io/shipcheck/backend/modules")).stream()
                .map(file -> classes.relativize(file).toString().replace('\\', '/'))
                .toList();

        for (String name : List.of("BuildIntegrityModule", "ManifestReader", "BuildCheck", "Discovery", "Summary", "Manifest", "ManifestProblem")) {
            assertTrue(
                    visited.contains("io/shipcheck/backend/modules/build_integrity/" + name + ".class"), name + " in " + visited);
        }
        List<Violation> found = SandboxScanner.scanTree(
                classes, classes.resolve("io/shipcheck/backend/modules/build_integrity"), n -> Layer.module(segment(n, "modules/")));
        assertEquals(List.of(), found);
    }

    @Test
    void givenTheScanOfTheModulesPackage_whenItsClassesAreListed_thenItVisitsTheInputSequenceModuleAndItsHelpers() throws Exception {
        Path classes = root(GenericEngineAdapter.class);

        List<String> visited = SandboxScanner.classFiles(classes.resolve("io/shipcheck/backend/modules")).stream()
                .map(file -> classes.relativize(file).toString().replace('\\', '/'))
                .toList();

        for (String name : List.of("InputSequenceModule", "RecordingReader", "Recording", "Discovery", "Summary", "Thresholds", "SequenceProblem")) {
            assertTrue(
                    visited.contains("io/shipcheck/backend/modules/input_sequence/" + name + ".class"), name + " in " + visited);
        }
        List<Violation> found = SandboxScanner.scanTree(
                classes, classes.resolve("io/shipcheck/backend/modules/input_sequence"), n -> Layer.module(segment(n, "modules/")));
        assertEquals(List.of(), found);
    }

    @Test
    void givenTheScanOfTheModulesPackage_whenItsClassesAreListed_thenItVisitsThePerformanceBudgetModuleAndItsHelpers() throws Exception {
        Path classes = root(GenericEngineAdapter.class);

        List<String> visited = SandboxScanner.classFiles(classes.resolve("io/shipcheck/backend/modules")).stream()
                .map(file -> classes.relativize(file).toString().replace('\\', '/'))
                .toList();

        for (String name : List.of("PerformanceBudgetModule", "CaptureReader", "Capture", "Discovery", "Model", "Summary", "CaptureProblem")) {
            assertTrue(
                    visited.contains("io/shipcheck/backend/modules/performance_budget/" + name + ".class"), name + " in " + visited);
        }
        List<Violation> found = SandboxScanner.scanTree(
                classes, classes.resolve("io/shipcheck/backend/modules/performance_budget"), n -> Layer.module(segment(n, "modules/")));
        assertEquals(List.of(), found);
    }

    @Test
    void givenTheScanOfTheModulesPackage_whenItsClassesAreListed_thenItVisitsTheAudioCuesModuleAndItsHelpers() throws Exception {
        Path classes = root(GenericEngineAdapter.class);

        List<String> visited = SandboxScanner.classFiles(classes.resolve("io/shipcheck/backend/modules")).stream()
                .map(file -> classes.relativize(file).toString().replace('\\', '/'))
                .toList();

        for (String name : List.of("AudioCuesModule", "LogReader", "AudioLog", "Discovery", "Model", "Summary", "LogProblem")) {
            assertTrue(visited.contains("io/shipcheck/backend/modules/audio_cues/" + name + ".class"), name + " in " + visited);
        }
        List<Violation> found = SandboxScanner.scanTree(
                classes, classes.resolve("io/shipcheck/backend/modules/audio_cues"), n -> Layer.module(segment(n, "modules/")));
        assertEquals(List.of(), found);
    }

    @Test
    void givenTheScanOfTheModulesPackage_whenItsClassesAreListed_thenItVisitsTheUiContrastModuleAndItsHelpers() throws Exception {
        Path classes = root(GenericEngineAdapter.class);

        List<String> visited = SandboxScanner.classFiles(classes.resolve("io/shipcheck/backend/modules")).stream()
                .map(file -> classes.relativize(file).toString().replace('\\', '/'))
                .toList();

        for (String name : List.of("UiContrastModule", "ExportReader", "UiExport", "Discovery", "Summary", "ExportProblem")) {
            assertTrue(visited.contains("io/shipcheck/backend/modules/ui_contrast/" + name + ".class"), name + " in " + visited);
        }
        List<Violation> found = SandboxScanner.scanTree(
                classes, classes.resolve("io/shipcheck/backend/modules/ui_contrast"), n -> Layer.module(segment(n, "modules/")));
        assertEquals(List.of(), found);
    }

    @Test
    void givenTheScanOfTheModulesPackage_whenItsClassesAreListed_thenItVisitsTheLayoutStressModuleAndItsHelpers() throws Exception {
        Path classes = root(GenericEngineAdapter.class);

        List<String> visited = SandboxScanner.classFiles(classes.resolve("io/shipcheck/backend/modules")).stream()
                .map(file -> classes.relativize(file).toString().replace('\\', '/'))
                .toList();

        for (String name : List.of("LayoutStressModule", "ExportReader", "LayoutExport", "Discovery", "Summary", "LayoutProblem")) {
            assertTrue(visited.contains("io/shipcheck/backend/modules/layout_stress/" + name + ".class"), name + " in " + visited);
        }
        List<Violation> found = SandboxScanner.scanTree(
                classes, classes.resolve("io/shipcheck/backend/modules/layout_stress"), n -> Layer.module(segment(n, "modules/")));
        assertEquals(List.of(), found);
    }

    @Test
    void givenTheScanOfTheModulesPackage_whenItsClassesAreListed_thenItVisitsTheSessionStabilityModuleAndItsHelpers() throws Exception {
        Path classes = root(GenericEngineAdapter.class);

        List<String> visited = SandboxScanner.classFiles(classes.resolve("io/shipcheck/backend/modules")).stream()
                .map(file -> classes.relativize(file).toString().replace('\\', '/'))
                .toList();

        for (String name : List.of("SessionStabilityModule", "SessionReader", "SessionLog", "Discovery", "Summary", "SessionProblem")) {
            assertTrue(visited.contains("io/shipcheck/backend/modules/session_stability/" + name + ".class"), name + " in " + visited);
        }
        List<Violation> found = SandboxScanner.scanTree(
                classes, classes.resolve("io/shipcheck/backend/modules/session_stability"), n -> Layer.module(segment(n, "modules/")));
        assertEquals(List.of(), found);
    }

    // ---- the scanner tests itself --------------------------------------------------------------

    @Test
    void givenADeliberatelyBadClass_whenScanned_thenEveryItemOfEveryGroupIsReported() throws Exception {
        List<Violation> found = scanFixture("BadFixture", Layer.module("fixture"));
        found = new java.util.ArrayList<>(found);
        found.addAll(SandboxScanner.scan("generated/Storage", referencing("jakarta/persistence/Entity", "jakarta/persistence/EntityManager"), Layer.module("fixture")));
        found.addAll(SandboxScanner.scan("generated/Images", referencing("javax/imageio/ImageIO", "java/awt/image/BufferedImage", "javax/swing/ImageIcon"), Layer.module("fixture")));
        found.addAll(SandboxScanner.scan("generated/Ai", referencing("io/shipcheck/backend/ai/AiAnalysisService"), Layer.module("fixture")));

        Set<String> references = found.stream().map(Violation::reference).collect(Collectors.toCollection(TreeSet::new));
        Set<String> expected = new TreeSet<>(List.of(
                // processes and loading
                "java/lang/ProcessBuilder",
                "java/lang/Runtime.exec",
                "java/lang/reflect/Method",
                "java/lang/ClassLoader",
                "java/lang/System.load",
                "java/lang/System.loadLibrary",
                "java/lang/invoke/MethodHandles$Lookup.defineClass",
                "java/lang/Class.forName",
                // network
                "java/net/Socket",
                "java/net/ServerSocket",
                "java/net/DatagramSocket",
                "java/net/MulticastSocket",
                "java/net/URL",
                "java/net/URLConnection",
                "java/net/HttpURLConnection",
                "java/net/http/HttpClient",
                "java/nio/channels/SocketChannel",
                "java/nio/channels/ServerSocketChannel",
                "java/nio/channels/DatagramChannel",
                "java/nio/channels/AsynchronousSocketChannel",
                "javax/net/SocketFactory",
                "java/net/InetAddress.getByName",
                "java/net/InetAddress.getAllByName",
                // environment and time
                "java/lang/System.getenv",
                "java/lang/System.getProperty",
                "java/lang/System.currentTimeMillis",
                "java/lang/System.nanoTime",
                "java/time/Instant.now",
                "java/time/LocalDateTime.now",
                // randomness
                "java/util/Random",
                "java/util/concurrent/ThreadLocalRandom",
                "java/util/UUID.randomUUID",
                // file system
                "java/nio/file/Files",
                "java/nio/file/Path",
                "java/io/File",
                "java/io/FileInputStream",
                "java/io/RandomAccessFile",
                "java/nio/channels/FileChannel",
                "java/util/zip/ZipFile",
                "java/util/jar/JarFile",
                // framework and storage
                "jakarta/ws/rs/Path",
                "jakarta/persistence/Entity",
                "jakarta/persistence/EntityManager",
                "java/sql/Connection",
                "javax/sql/DataSource",
                "io/agroal/api/AgroalDataSource",
                "org/flywaydb/core/Flyway",
                "io/vertx/core/Vertx",
                // parsers
                "javax/xml/parsers/DocumentBuilderFactory",
                "tools/jackson/databind/json/JsonMapper",
                // images (docs/ui-contrast.md, 7)
                "javax/imageio/ImageIO",
                "java/awt/image/BufferedImage",
                "javax/swing/ImageIcon",
                // AI
                "io/shipcheck/backend/ai/AiAnalysisService"));

        assertEquals(List.of(), expected.stream().filter(reference -> !references.contains(reference)).toList(), "references that were not caught");
        assertEquals(
                EnumSet.complementOf(EnumSet.of(Group.LAYERING)),
                found.stream().map(Violation::group).collect(Collectors.toCollection(() -> EnumSet.noneOf(Group.class))),
                "every group except layering has a violation here");
    }

    @Test
    void givenAModuleThatNamesAnEngine_whenScanned_thenTheLayeringRuleFails() throws Exception {
        List<Violation> found = scanFixture("EdgeToEngineFixture", Layer.module("fixture"));

        assertEquals(
                List.of(new Violation(FIXTURE_PACKAGE + "EdgeToEngineFixture", Group.LAYERING, "io/shipcheck/backend/engine/generic/GenericEngineAdapter")),
                found);
    }

    @Test
    void givenTheEdgesOfTheLayeringTable_whenScanned_thenOnlyTheForbiddenOnesFail() {
        String otherModule = "io/shipcheck/backend/modules/other/Rules";
        String otherSpi = "io/shipcheck/backend/modules/other/spi/Capability";
        String ownModule = "io/shipcheck/backend/modules/fixture/Rules";
        String ownEngine = "io/shipcheck/backend/engine/unity/Layout";
        String otherEngine = "io/shipcheck/backend/engine/godot/Layout";
        String core = "io/shipcheck/backend/core/ModuleRegistry";
        String spi = "io/shipcheck/backend/module/FindingSink";

        // a module: its own package and the SPI only
        assertEquals(List.of(), reasons(Layer.module("fixture"), ownModule, spi));
        assertEquals(List.of(otherModule), reasons(Layer.module("fixture"), otherModule));
        assertEquals(List.of(otherSpi), reasons(Layer.module("fixture"), otherSpi));
        assertEquals(List.of(core), reasons(Layer.module("fixture"), core));
        // an engine adapter: its own package, the SPI and the spi package of any module
        assertEquals(List.of(), reasons(Layer.engine("unity"), ownEngine, spi, otherSpi));
        assertEquals(List.of(ownModule), reasons(Layer.engine("unity"), ownModule));
        assertEquals(List.of(otherModule), reasons(Layer.engine("unity"), otherModule));
        assertEquals(List.of(otherEngine), reasons(Layer.engine("unity"), otherEngine));
        assertEquals(List.of(core), reasons(Layer.engine("unity"), core));
    }

    @Test
    void givenAClassThatFollowsTheRules_whenScanned_thenNothingIsReported() throws Exception {
        for (String name : List.of("CleanFixture", "CleanFixture$Pair", "CleanFixture$Kind")) {
            assertEquals(List.of(), scanFixture(name, Layer.module("fixture")), name);
        }
        assertFalse(SandboxScanner.classFiles(root(CleanFixtureAnchor.class).resolve(FIXTURE_PACKAGE)).isEmpty());
    }

    @Test
    void givenADirectoryThatDoesNotExist_whenScanned_thenItHasNoClasses() throws Exception {
        Path classes = root(GenericEngineAdapter.class);

        assertEquals(List.of(), SandboxScanner.classFiles(classes.resolve("io/shipcheck/backend/modules/nothing")));
    }

    // ---- helpers -------------------------------------------------------------------------------

    /** A stand-in anchor to find the test-classes root. */
    private static final class CleanFixtureAnchor {}

    private static List<String> reasons(Layer layer, String... references) {
        // a class file that does nothing but name the given classes
        byte[] bytes = referencing(references);
        return SandboxScanner.scan("generated/Probe", bytes, layer).stream().map(Violation::reference).sorted().toList();
    }

    private static List<Violation> scanFixture(String simpleName, Layer layer) throws IOException, URISyntaxException {
        Path file = root(CleanFixtureAnchor.class).resolve(FIXTURE_PACKAGE + simpleName + ".class");
        return SandboxScanner.scan(FIXTURE_PACKAGE + simpleName, Files.readAllBytes(file), layer);
    }

    private static Path root(Class<?> anchor) {
        try {
            return Path.of(anchor.getProtectionDomain().getCodeSource().getLocation().toURI());
        } catch (URISyntaxException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The module or engine id of {@code .../<kind>/<id>/...}; empty for a class directly in the package. */
    private static String segment(String className, String kind) {
        String rest = className.substring(className.indexOf(kind) + kind.length());
        int slash = rest.indexOf('/');
        return slash < 0 ? "" : rest.substring(0, slash);
    }

    /** A class file with one method that casts null to each of the given classes: it names them and does nothing. */
    private static byte[] referencing(String... internalNames) {
        return ClassFile.of().build(ClassDesc.of("generated.Probe"), builder -> builder.withMethodBody(
                "probe",
                java.lang.constant.MethodTypeDesc.ofDescriptor("()V"),
                ClassFile.ACC_STATIC,
                code -> {
                    for (String name : internalNames) {
                        code.aconst_null().checkcast(ClassDesc.ofInternalName(name)).pop();
                    }
                    code.return_();
                }));
    }
}
