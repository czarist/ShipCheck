package io.shipcheck.backend;

import io.quarkus.runtime.Quarkus;
import io.quarkus.runtime.annotations.QuarkusMain;
import io.shipcheck.backend.embedded.DesktopLauncher;
import io.shipcheck.backend.startup.Bootstrap;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.nio.file.Path;
import java.util.List;

/**
 * Entry point of the packaged backend: validate the configuration, then start Quarkus; in the {@code desktop}
 * profile the embedded database starts in between and the standard input is the lifeline
 * ({@link DesktopLauncher}).
 */
@QuarkusMain
public class Main {

    public static void main(String... args) {
        Bootstrap.useUtf8ForTheLog();
        System.setOut(Bootstrap.utf8(new FileOutputStream(FileDescriptor.out)));
        System.setErr(Bootstrap.utf8(new FileOutputStream(FileDescriptor.err)));
        List<String> profiles = Bootstrap.activeProfiles(System::getProperty, System::getenv);
        Bootstrap.launch(
                System::getenv,
                profiles,
                System.err,
                System::exit,
                () -> start(profiles, args));
    }

    private static void start(List<String> profiles, String[] args) {
        if (profiles.contains("desktop")) {
            DesktopLauncher.launch(
                    System::getenv,
                    System::getProperty,
                    Path.of(System.getProperty("user.dir")),
                    System.in,
                    System.err,
                    System::exit,
                    args);
        } else {
            Quarkus.run(args);
        }
    }
}
