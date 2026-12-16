package io.shipcheck.backend.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.attribute.GroupPrincipal;
import java.nio.file.attribute.UserPrincipal;
import java.nio.file.attribute.UserPrincipalLookupService;
import java.nio.file.attribute.UserPrincipalNotFoundException;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class ProcessUserTest {

    private static final UserPrincipal ADMINISTRATORS = () -> "BUILTIN\\Administrators";

    /** A lookup service that knows the given names only and records what it was asked. */
    private static final class FakeLookup extends UserPrincipalLookupService {
        final List<String> asked = new ArrayList<>();
        final String known;
        final UserPrincipal account = () -> "RUNNER\\runneradmin";

        FakeLookup(String known) {
            this.known = known;
        }

        @Override
        public UserPrincipal lookupPrincipalByName(String name) throws IOException {
            asked.add(name);
            if (!name.equals(known)) {
                throw new UserPrincipalNotFoundException(name);
            }
            return account;
        }

        @Override
        public GroupPrincipal lookupPrincipalByGroupName(String group) throws IOException {
            throw new UserPrincipalNotFoundException(group);
        }
    }

    @Test
    void regression_elevatedOwnerIsNotTheAccountTheListNames() {
        FakeLookup lookup = new FakeLookup("runneradmin");

        UserPrincipal named = ProcessUser.of(lookup, "runneradmin", ADMINISTRATORS);

        assertSame(lookup.account, named, "the account found by name wins over the reported owner");
        assertEquals(List.of("runneradmin"), lookup.asked);
    }

    @Test
    void givenAnUnknownOrBlankName_whenLookedUp_thenTheFallbackIsUsed() {
        FakeLookup lookup = new FakeLookup("runneradmin");

        assertSame(ADMINISTRATORS, ProcessUser.of(lookup, "someone-else", ADMINISTRATORS));
        assertSame(ADMINISTRATORS, ProcessUser.of(lookup, " ", ADMINISTRATORS));
        assertSame(ADMINISTRATORS, ProcessUser.of(lookup, null, ADMINISTRATORS));
        assertEquals(List.of("someone-else"), lookup.asked, "a blank name is not looked up");
    }

    @Test
    void givenALookupThatFailsUnexpectedly_whenLookedUp_thenTheFallbackIsUsed() {
        UserPrincipalLookupService broken = new UserPrincipalLookupService() {
            @Override
            public UserPrincipal lookupPrincipalByName(String name) {
                throw new SecurityException("no");
            }

            @Override
            public GroupPrincipal lookupPrincipalByGroupName(String group) {
                throw new SecurityException("no");
            }
        };

        assertSame(ADMINISTRATORS, ProcessUser.of(broken, "x", ADMINISTRATORS));
    }

    @Test
    void givenThePathOverload_whenLookedUp_thenItAsksTheFileSystemForTheUserNameProperty() throws IOException {
        Path any = Path.of(".").toAbsolutePath();
        String name = System.getProperty("user.name");
        UserPrincipal expected;
        try {
            expected = any.getFileSystem().getUserPrincipalLookupService().lookupPrincipalByName(name);
        } catch (IOException e) {
            expected = ADMINISTRATORS;
        }

        assertEquals(expected, ProcessUser.of(any, ADMINISTRATORS));
    }
}
