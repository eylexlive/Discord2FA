package io.github.eylexlive.discord2fa.core;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class IpAddressesTest {

    @Test
    void normalize() {
        assertEquals("203.0.113.7", IpAddresses.normalize(" /203.0.113.7 "));
        assertEquals("203.0.113.7", IpAddresses.normalize("::FFFF:203.0.113.7"));
        assertEquals("2001:db8::1", IpAddresses.normalize("[2001:DB8::1]"));
        assertEquals("fe80::1", IpAddresses.normalize("fe80::1%eth0"));
        assertEquals("", IpAddresses.normalize(null));
    }

    @Test
    void maskNeverShowsWholeAddress() {
        assertEquals("203.0.x.x", IpAddresses.mask("203.0.113.7"));
        assertEquals("2001:db8:x:x", IpAddresses.mask("2001:db8:85a3::8a2e:370:7334"));
        assertEquals("0:0:x:x", IpAddresses.mask("::1"));
        assertEquals("unknown", IpAddresses.mask(null));
        assertEquals("unknown", IpAddresses.mask("not-an-ip"));
    }

    /** Privacy pass (user goal: neither the server's nor a VPS's address in shared logs). */
    @Test
    void redactAddressesMasksEveryLiteralInFreeText() {
        assertEquals("Access denied for user 'd2fa'@'203.0.x.x' (using password: YES)",
                IpAddresses.redactAddresses("Access denied for user 'd2fa'@'203.0.113.7' (using password: YES)"));
        assertEquals("Failed to connect to /198.51.x.x:1080", IpAddresses.redactAddresses(
                "Failed to connect to /198.51.100.4:1080"));
        assertEquals("to [2001:db8:x:x]:3306", IpAddresses.redactAddresses("to [2001:db8:85a3::7334]:3306"));
        assertEquals("at 10:30:00, Unknown database 'mc'", IpAddresses.redactAddresses("at 10:30:00, Unknown database 'mc'"));
        assertEquals("", IpAddresses.redactAddresses(null));
    }

    @Test
    void maskHostHidesOnlyAddressLiterals() {
        assertEquals("203.0.x.x", IpAddresses.maskHost("203.0.113.7"));
        assertEquals("db.example", IpAddresses.maskHost("db.example"));
        assertEquals("localhost", IpAddresses.maskHost("localhost"));
        assertEquals("", IpAddresses.maskHost(null));
    }
}
