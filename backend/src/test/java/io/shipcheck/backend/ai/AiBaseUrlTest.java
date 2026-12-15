package io.shipcheck.backend.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.ai.AiBaseUrl.Problem;
import java.net.InetAddress;
import java.net.URI;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("unit")
class AiBaseUrlTest {

    private static void assertProblem(Problem expected, String url) {
        AiBaseUrl.Check check = AiBaseUrl.check(url);
        assertEquals(expected, check.problem(), url);
        if (expected == Problem.NONE) {
            assertNotNull(check.uri());
        } else {
            assertNull(check.uri());
        }
    }

    @Test
    void httpsIsAccepted() {
        assertProblem(Problem.NONE, "https://api.openai.com/v1");
        assertProblem(Problem.NONE, "https://example.com:8443/v1/");
        assertProblem(Problem.NONE, "HTTPS://Example.com/v1");
        assertProblem(Problem.NONE, "https://10.0.0.5/v1");
        assertProblem(Problem.NONE, "https://192.168.1.20:11434/v1");
    }

    @Test
    void plainHttpIsAcceptedOnTheLoopbackOnly() {
        assertProblem(Problem.NONE, "http://127.0.0.1:11434/v1");
        assertProblem(Problem.NONE, "http://localhost:1234/v1");
        assertProblem(Problem.NONE, "http://LOCALHOST/v1");
        assertProblem(Problem.NONE, "http://[::1]:8080/v1");
        assertProblem(Problem.INSECURE, "http://example.com/v1");
        assertProblem(Problem.INSECURE, "http://10.0.0.5/v1");
        assertProblem(Problem.INSECURE, "http://127.0.0.2/v1");
        assertNotEquals(Problem.NONE, AiBaseUrl.check("http://2130706433/v1").problem());
        assertProblem(Problem.INSECURE, "http://localhost.example.com/v1");
        assertProblem(Problem.INSECURE, "http://localhost./v1");
        assertNotEquals(Problem.NONE, AiBaseUrl.check("http://127.1/v1").problem());
        assertNotEquals(Problem.NONE, AiBaseUrl.check("http://127/v1").problem());
    }

    /**
     * B6: docs/api.md puts the plain-http policy last among the checks of a field, so a host that is never a model server
     * is the unsafe verdict (invalid_url on the wire) also over plain http, not the insecure one.
     */
    @Test
    void anUnsafeHostIsUnsafeOverPlainHttpToo() {
        assertProblem(Problem.UNSAFE, "http://169.254.169.254/latest/meta-data");
        assertProblem(Problem.UNSAFE, "http://metadata.google.internal/v1");
        assertProblem(Problem.UNSAFE, "http://100.100.100.200/v1");
        assertProblem(Problem.UNSAFE, "http://[fe80::1]/v1");
        assertProblem(Problem.UNSAFE, "http://0.0.0.0/v1");
        assertProblem(Problem.INSECURE, "http://example.com/v1");
    }

    @Test
    void otherSchemesAreNotAccepted() {
        for (String url : new String[] {
            "ftp://example.com/v1", "file:///etc/passwd", "gopher://example.com", "ws://localhost/v1", "javascript:alert(1)",
            "//example.com/v1", "example.com/v1", "/v1", "https:/example.com", "https://"
        }) {
            assertProblem(Problem.INVALID, url);
        }
    }

    @Test
    void credentialsQueryAndFragmentAreNotAccepted() {
        assertProblem(Problem.INVALID, "https://user:pass@example.com/v1");
        assertProblem(Problem.INVALID, "https://user@example.com/v1");
        assertProblem(Problem.INVALID, "https://example.com/v1?key=abc");
        assertProblem(Problem.INVALID, "https://example.com/v1?");
        assertProblem(Problem.INVALID, "https://example.com/v1#frag");
        assertProblem(Problem.INVALID, "https://example.com\\@evil.test/v1");
        assertProblem(Problem.INVALID, "https://example.com:0/v1");
    }

    @Test
    void thePortIsFromOneTo65535() {
        assertProblem(Problem.NONE, "https://example.com:1/v1");
        assertProblem(Problem.NONE, "https://example.com:65535/v1");
        assertProblem(Problem.INVALID, "https://example.com:65536/v1");
        assertProblem(Problem.INVALID, "https://x:99999");
        assertProblem(Problem.INVALID, "https://example.com:99999999999999/v1");
        assertProblem(Problem.INVALID, "http://127.0.0.1:70000/v1");
    }

    @Test
    void aHostWithAnUnderscoreIsNotAccepted() {
        assertProblem(Problem.INVALID, "https://my_host.example.com/v1");
        assertProblem(Problem.INVALID, "https://_dmarc.example.com/v1");
    }

    @Test
    void theSchemeAndTheHostAreReturnedInLowerCase() {
        assertEquals(URI.create("https://example.com:8443/v1/Path"), AiBaseUrl.check("HTTPS://Example.COM:8443/v1/Path").uri());
        assertEquals(URI.create("http://localhost:1234"), AiBaseUrl.check("HTTP://LocalHost:1234").uri());
        assertEquals(URI.create("http://[::1]:8080/v1"), AiBaseUrl.check("http://[::1]:8080/v1").uri());
    }

    @Test
    void whitespaceControlAndNonAsciiAreNotAccepted() {
        assertProblem(Problem.INVALID, " https://example.com/v1");
        assertProblem(Problem.INVALID, "https://example.com/v1 ");
        assertProblem(Problem.INVALID, "https://exam ple.com/v1");
        assertProblem(Problem.INVALID, "https://example.com/v1\n");
        assertProblem(Problem.INVALID, "https://example.com/vé1");
        assertProblem(Problem.INVALID, "https://example.com/\u007f");
    }

    @Test
    void nullEmptyAndTooLongAreNotAccepted() {
        assertProblem(Problem.INVALID, null);
        assertProblem(Problem.INVALID, "");
        String prefix = "https://example.com/";
        assertProblem(Problem.NONE, prefix + "a".repeat(AiBaseUrl.MAX_LENGTH - prefix.length()));
        assertProblem(Problem.INVALID, prefix + "a".repeat(AiBaseUrl.MAX_LENGTH - prefix.length() + 1));
    }

    @Test
    void metadataAddressesAndNamesAreRefused() {
        assertProblem(Problem.UNSAFE, "https://169.254.169.254/v1");
        assertProblem(Problem.UNSAFE, "https://169.254.0.1/v1");
        // 169.254.169.254 written as one number: whichever way the URI parser reads it, it is not accepted
        assertNotEquals(Problem.NONE, AiBaseUrl.check("https://2852039166/v1").problem());
        assertNotEquals(Problem.NONE, AiBaseUrl.check("https://0xa9fea9fe/v1").problem());
        for (String odd : new String[] {"1.2.3", "0x7f.1", "999.1.1.1", "0x0", "99999999999", "4294967296"}) {
            assertNotEquals(Problem.NONE, AiBaseUrl.check("https://" + odd + "/v1").problem(), odd);
        }
        assertProblem(Problem.UNSAFE, "https://[fe80::1]/v1");
        assertProblem(Problem.UNSAFE, "https://[::ffff:169.254.169.254]/v1");
        assertProblem(Problem.UNSAFE, "https://0.0.0.0/v1");
        assertProblem(Problem.UNSAFE, "https://[::]/v1");
        assertProblem(Problem.UNSAFE, "https://224.0.0.1/v1");
        assertProblem(Problem.UNSAFE, "https://metadata.google.internal/v1");
        assertProblem(Problem.UNSAFE, "https://METADATA.GOOGLE.INTERNAL./v1");
        assertProblem(Problem.UNSAFE, "https://metadata/v1");
    }

    @Test
    void theOddSpellingsOfTheMetadataAddressAreRefused() {
        // each of these is 169.254.169.254, or something that no model server is at, in a spelling that a lookup could read
        for (String host : new String[] {
            "0251.254.0251.254", "0251.0376.0251.0376", "169.254.169.254.", "127", "127.1", "0x7f.0.0.1", "0xa9fea9fe", "01.2.3.4",
            "1.2.3.04", "256.1.1.1", "1.2.3", "1.2.3.4.5", "[::ffff:a9fe:a9fe]", "[::ffff:169.254.169.254]", "[fe80::1%eth0]",
            "[::169.254.169.254]", "[::a9fe:a9fe]", "[64:ff9b::169.254.169.254]", "[fd00:ec2::254]", "100.100.100.200", "168.63.129.16",
            "0.1.2.3", "0.255.255.255"
        }) {
            assertNotEquals(Problem.NONE, AiBaseUrl.check("https://" + host + "/v1").problem(), host);
        }
        // and the ones that the parser reads as a host must be refused by the address and not by luck
        for (String host : new String[] {
            "[::ffff:a9fe:a9fe]", "[::ffff:169.254.169.254]", "[::169.254.169.254]", "[64:ff9b::169.254.169.254]",
            "[fd00:ec2::254]", "100.100.100.200", "168.63.129.16", "0.1.2.3"
        }) {
            assertProblem(Problem.UNSAFE, "https://" + host + "/v1");
        }
        assertNotEquals(Problem.NONE, AiBaseUrl.check("https://x:99999/v1").problem());
    }

    @Test
    void aPlainDottedQuadIsAcceptedAndNothingElseThatIsMadeOfDigits() {
        assertProblem(Problem.NONE, "https://10.0.0.5/v1");
        assertProblem(Problem.NONE, "https://8.8.8.8/v1");
        assertProblem(Problem.NONE, "https://100.100.100.201/v1");
        assertProblem(Problem.NONE, "https://168.63.129.17/v1");
        assertProblem(Problem.NONE, "https://[fd00:ec2::255]/v1");
        assertProblem(Problem.NONE, "https://[2001:db8::1]/v1");
    }

    @Test
    void privateRangesAndLoopbackAreAllowedOnPurpose() {
        assertFalse(AiBaseUrl.isUnsafe(address("10.1.2.3")));
        assertFalse(AiBaseUrl.isUnsafe(address("172.16.0.1")));
        assertFalse(AiBaseUrl.isUnsafe(address("192.168.0.9")));
        assertFalse(AiBaseUrl.isUnsafe(address("127.0.0.1")));
        assertFalse(AiBaseUrl.isUnsafe(address("::1")));
        assertFalse(AiBaseUrl.isUnsafe(address("fd00::1")));
        assertTrue(AiBaseUrl.isUnsafe(address("169.254.169.254")));
        assertTrue(AiBaseUrl.isUnsafe(address("fe80::1")));
        assertTrue(AiBaseUrl.isUnsafe(address("0.0.0.0")));
        assertTrue(AiBaseUrl.isUnsafe(address("ff02::1")));
        assertTrue(AiBaseUrl.isUnsafe(address("0.1.2.3")));
        assertTrue(AiBaseUrl.isUnsafe(address("100.100.100.200")));
        assertTrue(AiBaseUrl.isUnsafe(address("168.63.129.16")));
        assertTrue(AiBaseUrl.isUnsafe(address("fd00:ec2::254")));
        assertTrue(AiBaseUrl.isUnsafe(address("::a9fe:a9fe")));
        assertTrue(AiBaseUrl.isUnsafe(address("64:ff9b::a9fe:a9fe")));
        assertFalse(AiBaseUrl.isUnsafe(address("64:ff9b::808:808")));
        assertFalse(AiBaseUrl.isUnsafe(address("::808:808")));
    }

    @Test
    void theEndpointHasTheSchemeAndTheHostInLowerCase() {
        assertEquals(
                URI.create("http://localhost:11434/v1/chat/completions"),
                AiBaseUrl.endpoint(URI.create("HTTP://LOCALHOST:11434/v1/")));
        assertEquals(URI.create("https://a.test/Path%20x/chat/completions"), AiBaseUrl.endpoint(URI.create("HTTPS://A.TEST/Path%20x")));
        assertEquals(URI.create("http://[::1]:8080/chat/completions"), AiBaseUrl.endpoint(URI.create("http://[::1]:8080")));
    }

    @Test
    void theEndpointIsTheBaseWithTheChatCompletionsPath() {
        assertEquals(URI.create("https://a.test/v1/chat/completions"), AiBaseUrl.endpoint(URI.create("https://a.test/v1")));
        assertEquals(URI.create("https://a.test/v1/chat/completions"), AiBaseUrl.endpoint(URI.create("https://a.test/v1/")));
        assertEquals(URI.create("https://a.test/chat/completions"), AiBaseUrl.endpoint(URI.create("https://a.test")));
        assertEquals(URI.create("http://127.0.0.1:1/chat/completions"), AiBaseUrl.endpoint(URI.create("http://127.0.0.1:1//")));
    }

    @Test
    void loopbackIsRecognizedByTheTextOfTheHost() {
        assertTrue(AiBaseUrl.isLoopback("127.0.0.1"));
        assertTrue(AiBaseUrl.isLoopback("localhost"));
        assertTrue(AiBaseUrl.isLoopback("LocalHost"));
        assertTrue(AiBaseUrl.isLoopback("[::1]"));
        assertFalse(AiBaseUrl.isLoopback("127.0.0.2"));
        assertFalse(AiBaseUrl.isLoopback("example.com"));
    }

    private static InetAddress address(String literal) {
        try {
            return InetAddress.getByName(literal);
        } catch (java.net.UnknownHostException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The scan that replaced a backtracking pattern says what that pattern said (the regression test of the ReDoS finding). */
    @Test
    void givenAnySpelling_whenTheNumericHostIsScanned_thenItAgreesWithTheOldPatternAndNeverBacktracks() {
        java.util.regex.Pattern old = java.util.regex.Pattern.compile("(?:0[xX][0-9a-fA-F]*|[0-9]+)(?:\\.(?:0[xX][0-9a-fA-F]*|[0-9]+))*");
        String[] samples = {"", ".", "0", "0x", "0X", "0xg", "0x1F", "1.2.3.4", "1..2", ".1", "1.", "1.0x", "0x.1", "00x1", "0x1.0X2", "1a",
            "a1", "127.0.0.1", "0xa9fea9fe", "1.2.3.4.5.6", "x", "0xx", "9.9.9.9a", "٣.1"};
        for (String sample : samples) {
            assertEquals(old.matcher(sample).matches(), AiBaseUrl.isNumericHost(sample), "[" + sample + "]");
        }
        String long1 = "0".repeat(100_000) + "x";
        String long2 = "1.".repeat(50_000) + "!";
        long begun = System.nanoTime();
        assertEquals(false, AiBaseUrl.isNumericHost(long1));
        assertEquals(false, AiBaseUrl.isNumericHost(long2));
        assertEquals(true, AiBaseUrl.isNumericHost("1.".repeat(50_000) + "1"));
        assertEquals(true, (System.nanoTime() - begun) < 2_000_000_000L, "linear time");
    }
}
