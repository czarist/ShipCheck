package io.shipcheck.backend.embedded;

/**
 * How the application reaches the embedded database. Its {@code toString} never prints the password.
 *
 * @param jdbcUrl {@code jdbc:postgresql://127.0.0.1:<port>/postgres}, never a name that could resolve elsewhere
 * @param serverVersion the version the server reported, for the log
 */
public record DatabaseConnection(String jdbcUrl, String username, String password, int port, String serverVersion) {

    @Override
    public String toString() {
        return "DatabaseConnection[jdbcUrl=" + jdbcUrl + ", username=" + username + ", password=<hidden>, port=" + port
                + ", serverVersion=" + serverVersion + "]";
    }
}
