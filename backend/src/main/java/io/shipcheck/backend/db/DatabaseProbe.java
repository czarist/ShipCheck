package io.shipcheck.backend.db;

/** Answers whether the database can be used right now (the {@code database} check of GET /health). */
public interface DatabaseProbe {

    boolean isUp();
}
