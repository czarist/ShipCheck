package io.shipcheck.backend.sandbox.fixture;

import java.io.File;
import java.io.FileInputStream;
import java.io.RandomAccessFile;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Method;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.MulticastSocket;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.URLConnection;
import java.net.http.HttpClient;
import java.nio.channels.AsynchronousSocketChannel;
import java.nio.channels.DatagramChannel;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/**
 * A deliberately bad class for the self-test of {@code ModuleSandboxTest}: it is compiled with the tests,
 * lives in a package the production scan never visits, and references one item of every forbidden group
 * that the test classpath can compile (the storage and AI groups are built by the test with the class-file
 * API, because those packages are not on the classpath). Nothing here runs.
 */
@SuppressWarnings({"unused", "deprecation", "removal"})
public final class BadFixture {

    void processesAndLoading() throws Exception {
        new ProcessBuilder("x").start();
        Runtime.getRuntime().exec("x");
        Method method = null;
        ClassLoader loader = ClassLoader.getSystemClassLoader();
        System.load("x");
        System.loadLibrary("x");
        MethodHandles.lookup().defineClass(new byte[0]);
        Class.forName("x");
    }

    void network() throws Exception {
        new Socket();
        new ServerSocket();
        new DatagramSocket();
        new MulticastSocket();
        URI.create("http://x").toURL().openConnection();
        URLConnection connection = null;
        HttpURLConnection http = (HttpURLConnection) null;
        HttpClient.newHttpClient();
        SocketChannel.open();
        ServerSocketChannel.open();
        DatagramChannel.open();
        AsynchronousSocketChannel.open();
        InetAddress.getByName("x");
        InetAddress.getAllByName("x");
    }

    void environmentAndTime() {
        System.getenv("X");
        System.getProperty("x");
        System.currentTimeMillis();
        System.nanoTime();
        Instant.now();
        LocalDateTime.now();
    }

    void randomness() {
        new Random();
        ThreadLocalRandom.current();
        UUID.randomUUID();
    }

    void fileSystem() throws Exception {
        Files.exists(Path.of("x"));
        new File("x");
        new FileInputStream("x");
        new RandomAccessFile("x", "r");
    }

    @jakarta.ws.rs.Path("/x")
    void framework() {}

    /** Storage and framework classes, named in the descriptor of the method, which every class file has. */
    void storageAndFrameworks(
            java.sql.Connection connection,
            javax.sql.DataSource dataSource,
            io.agroal.api.AgroalDataSource pool,
            org.flywaydb.core.Flyway flyway,
            io.vertx.core.Vertx vertx) {}

    /** More ways to reach a file or a connection than the classes of the first list. */
    void otherDoors(java.util.zip.ZipFile zip, java.util.jar.JarFile jar, java.nio.channels.FileChannel channel, javax.net.SocketFactory sockets) {}

    void parsers() throws Exception {
        javax.xml.parsers.DocumentBuilderFactory.newInstance();
        tools.jackson.databind.json.JsonMapper.builder();
    }
}
