package io.shipcheck.backend;

import io.quarkus.runtime.Quarkus;
import io.quarkus.runtime.annotations.QuarkusMain;
import io.shipcheck.backend.startup.Bootstrap;
import java.io.FileDescriptor;
import java.io.FileOutputStream;

/** Entry point of the packaged backend: validate the configuration, then start Quarkus. */
@QuarkusMain
public class Main {

    public static void main(String... args) {
        Bootstrap.useUtf8ForTheLog();
        System.setOut(Bootstrap.utf8(new FileOutputStream(FileDescriptor.out)));
        System.setErr(Bootstrap.utf8(new FileOutputStream(FileDescriptor.err)));
        Bootstrap.launch(
                System::getenv,
                Bootstrap.activeProfiles(System::getProperty, System::getenv),
                System.err,
                System::exit,
                () -> Quarkus.run(args));
    }
}
