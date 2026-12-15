package io.shipcheck.backend.settings;

import java.util.Optional;

/**
 * Where the one secret of ShipCheck, the API key of the user's AI endpoint, is kept between runs of the backend.
 * It is a seam: {@link ProtectedFileSecretStore} is the implementation (a file only its owner can use, see its
 * documentation for what that does and does not protect against); an operating system keystore would be another
 * implementation of this interface, not a change of its callers.
 *
 * <p>Rules for every implementation: a value is never logged, never put into a message of an exception and never
 * returned by anything but {@link #read()}; a failure is a {@link SecretStoreException} that names what failed, never
 * the value. The API says whether a key is stored from a flag in the database, so {@code GET /settings} never calls a
 * store.
 */
public interface SecretStore {

    /** Stores the key, replacing the one that is stored; after a failure the previous key (or none) is still what is stored. */
    void put(String value);

    /** The stored key, or empty when none is stored. */
    Optional<String> read();

    /** Removes the stored key and anything left of an earlier write; nothing stored is not an error. */
    void clear();
}
