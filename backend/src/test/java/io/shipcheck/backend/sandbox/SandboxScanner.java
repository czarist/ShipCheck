package io.shipcheck.backend.sandbox;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.classfile.constantpool.MemberRefEntry;
import java.lang.classfile.constantpool.PoolEntry;
import java.lang.classfile.constantpool.Utf8Entry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * The sandbox rules of docs/module-interface.md ("Sandbox") applied to compiled classes with the class-file
 * API of the JDK. A class is read, never loaded: every class it names (in its constant pool and in the
 * descriptors and signatures that mention classes) and every method or field it uses is checked against the
 * groups of forbidden references. It is a lint for mistakes and for review, not a security boundary against
 * hostile code (decision M1: modules are only compiled in).
 */
final class SandboxScanner {

    /** The groups of the table in docs/module-interface.md. */
    enum Group {
        PROCESSES_AND_LOADING,
        NETWORK,
        ENVIRONMENT_AND_TIME,
        RANDOMNESS,
        FILE_SYSTEM,
        FRAMEWORK_AND_STORAGE,
        PARSERS,
        IMAGES,
        AI,
        LAYERING
    }

    /** A module ({@code modules.<id>}) or an engine adapter ({@code engine.<engine>}). */
    record Layer(boolean engine, String name) {

        static Layer module(String id) {
            return new Layer(false, id);
        }

        static Layer engine(String name) {
            return new Layer(true, name);
        }
    }

    record Violation(String className, Group group, String reference) {}

    private static final String BACKEND = "io/shipcheck/backend/";
    private static final Pattern DESCRIPTOR_CLASS = Pattern.compile("L([A-Za-z0-9_$/]+);");

    private static final Set<String> PROCESS_CLASSES =
            Set.of("java/lang/ProcessBuilder", "java/lang/Process", "java/lang/ClassLoader");
    private static final Set<String> NETWORK_CLASSES = Set.of(
            "java/net/Socket",
            "java/net/ServerSocket",
            "java/net/DatagramSocket",
            "java/net/MulticastSocket",
            "java/net/URL",
            "java/net/URLConnection",
            "java/net/HttpURLConnection",
            "java/nio/channels/SocketChannel",
            "java/nio/channels/ServerSocketChannel",
            "java/nio/channels/DatagramChannel",
            "java/nio/channels/AsynchronousSocketChannel");
    private static final Set<String> RANDOM_CLASSES = Set.of(
            "java/util/Random",
            "java/util/SplittableRandom",
            "java/util/concurrent/ThreadLocalRandom",
            "java/security/SecureRandom");
    private static final Set<String> FILE_CLASSES = Set.of(
            "java/io/File",
            "java/io/FileInputStream",
            "java/io/FileOutputStream",
            "java/io/FileReader",
            "java/io/FileWriter",
            "java/io/FileDescriptor",
            "java/io/RandomAccessFile",
            "java/nio/channels/FileChannel",
            "java/util/zip/ZipFile",
            "java/util/jar/JarFile");

    private SandboxScanner() {}

    /** Scans every class file under {@code directory} (a package folder of a classes root); the layer of each comes from {@code layerOf}. */
    static List<Violation> scanTree(Path root, Path directory, Function<String, Layer> layerOf) {
        List<Violation> found = new ArrayList<>();
        for (Path file : classFiles(directory)) {
            String className = root.relativize(file).toString().replace('\\', '/').replaceAll("\\.class$", "");
            try {
                found.addAll(scan(className, Files.readAllBytes(file), layerOf.apply(className)));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        return found;
    }

    static List<Path> classFiles(Path directory) {
        if (!Files.isDirectory(directory)) {
            return List.of();
        }
        try (Stream<Path> files = Files.walk(directory)) {
            return files.filter(file -> file.toString().endsWith(".class")).sorted().toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static List<Violation> scan(String className, byte[] bytes, Layer layer) {
        ClassModel model = ClassFile.of().parse(bytes);
        Set<String> classes = new TreeSet<>();
        List<String[]> members = new ArrayList<>();
        for (PoolEntry entry : model.constantPool()) {
            if (entry instanceof ClassEntry classEntry) {
                String name = classEntry.asInternalName();
                if (name.startsWith("[")) {
                    classesIn(name, classes);
                } else {
                    classes.add(name);
                }
            } else if (entry instanceof MemberRefEntry member) {
                members.add(new String[] {member.owner().asInternalName(), member.name().stringValue()});
            } else if (entry instanceof Utf8Entry text) {
                classesIn(text.stringValue(), classes);
            }
        }
        // A class may name itself and its nested classes, wherever the file lives.
        String outer = className.contains("$") ? className.substring(0, className.indexOf('$')) : className;
        classes.removeIf(name -> name.equals(outer) || name.startsWith(outer + "$"));
        List<Violation> violations = new ArrayList<>();
        for (String name : classes) {
            Group group = groupOfClass(name, layer);
            if (group != null) {
                violations.add(new Violation(className, group, name));
            }
        }
        for (String[] member : members) {
            Group group = groupOfMember(member[0], member[1]);
            if (group != null) {
                violations.add(new Violation(className, group, member[0] + "." + member[1]));
            }
        }
        return violations;
    }

    private static void classesIn(String text, Set<String> into) {
        Matcher matcher = DESCRIPTOR_CLASS.matcher(text);
        while (matcher.find()) {
            into.add(matcher.group(1));
        }
    }

    private static Group groupOfClass(String name, Layer layer) {
        if (PROCESS_CLASSES.contains(name) || name.startsWith("java/lang/reflect/")) {
            return Group.PROCESSES_AND_LOADING;
        }
        // javax.net: socket factories and TLS, which open connections too
        if (NETWORK_CLASSES.contains(name) || name.startsWith("java/net/http/") || name.startsWith("javax/net/")) {
            return Group.NETWORK;
        }
        if (RANDOM_CLASSES.contains(name)) {
            return Group.RANDOMNESS;
        }
        if (FILE_CLASSES.contains(name) || name.startsWith("java/nio/file/")) {
            return Group.FILE_SYSTEM;
        }
        if (name.startsWith("jakarta/persistence/")
                || name.startsWith("jakarta/ws/rs/")
                || name.startsWith("java/sql/")
                || name.startsWith("javax/sql/")
                || name.startsWith("io/agroal/")
                || name.startsWith("org/flywaydb/")
                || name.startsWith("io/vertx/")) {
            return Group.FRAMEWORK_AND_STORAGE;
        }
        if (name.startsWith("javax/xml/")
                || name.startsWith("org/xml/")
                || name.startsWith("org/w3c/dom/")
                || name.startsWith("tools/jackson/")
                || name.startsWith("com/fasterxml/jackson/")) {
            return Group.PARSERS;
        }
        // docs/ui-contrast.md 7: the module has no way to open a picture
        if (name.startsWith("javax/imageio/") || name.startsWith("java/awt/image/") || name.startsWith("javax/swing/")) {
            return Group.IMAGES;
        }
        if (name.startsWith(BACKEND + "ai/")) {
            return Group.AI;
        }
        if (name.startsWith(BACKEND) && !allowedBackendReference(name, layer)) {
            return Group.LAYERING;
        }
        return null;
    }

    /**
     * A module may use the SPI and its own packages; an engine adapter the SPI, its own package and the
     * {@code spi} package of any module (the capability interfaces it implements).
     */
    private static boolean allowedBackendReference(String name, Layer layer) {
        if (name.startsWith(BACKEND + "module/")) {
            return true;
        }
        if (layer.engine()) {
            return name.startsWith(BACKEND + "engine/" + layer.name() + "/")
                    || name.matches("io/shipcheck/backend/modules/[a-z][a-z0-9_]*/spi/.*");
        }
        return name.startsWith(BACKEND + "modules/" + layer.name() + "/");
    }

    private static Group groupOfMember(String owner, String name) {
        boolean runtime = owner.equals("java/lang/Runtime") && name.equals("exec");
        boolean loading = owner.equals("java/lang/System") && (name.equals("load") || name.equals("loadLibrary"));
        boolean define = owner.equals("java/lang/invoke/MethodHandles$Lookup") && name.startsWith("defineClass");
        boolean forName = owner.equals("java/lang/Class") && name.equals("forName");
        if (runtime || loading || define || forName) {
            return Group.PROCESSES_AND_LOADING;
        }
        if (owner.equals("java/net/InetAddress") && (name.equals("getByName") || name.equals("getAllByName"))) {
            return Group.NETWORK;
        }
        boolean environment = owner.equals("java/lang/System")
                && Set.of("getenv", "getProperty", "getProperties", "currentTimeMillis", "nanoTime").contains(name);
        boolean time = owner.startsWith("java/time/") && (name.equals("now") || (owner.equals("java/time/Clock") && name.startsWith("system")));
        if (environment || time) {
            return Group.ENVIRONMENT_AND_TIME;
        }
        if ((owner.equals("java/util/UUID") && name.equals("randomUUID")) || (owner.equals("java/lang/Math") && name.equals("random"))) {
            return Group.RANDOMNESS;
        }
        return null;
    }
}
