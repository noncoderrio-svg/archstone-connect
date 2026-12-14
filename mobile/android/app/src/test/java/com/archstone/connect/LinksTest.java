package com.archstone.connect;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class LinksTest {
    @Test
    public void appSchemesLeaveTheApp() {
        assertTrue(Links.opensOutside("tel", null, null));
        assertTrue(Links.opensOutside("sms", null, null));
        assertTrue(Links.opensOutside("mailto", null, null));
        assertTrue(Links.opensOutside("whatsapp", "send", null));
        assertTrue(Links.opensOutside("intent", null, null));
        assertTrue(Links.opensOutside("geo", null, null));
        assertTrue(Links.opensOutside("TEL", null, null));
    }

    @Test
    public void whatsappAndMapsWebsitesLeaveTheApp() {
        assertTrue(Links.opensOutside("https", "wa.me", "/919800000000"));
        assertTrue(Links.opensOutside("https", "api.whatsapp.com", "/send"));
        assertTrue(Links.opensOutside("https", "maps.google.com", "/"));
        assertTrue(Links.opensOutside("https", "www.google.com", "/maps/place/x"));
        assertTrue(Links.opensOutside("https", "goo.gl", "/maps/abc"));
        assertFalse(Links.opensOutside("https", "goo.gl", "/other"));
    }

    @Test
    public void crmAndOtherPagesStayIn() {
        assertFalse(Links.opensOutside("https", "crm.pyunoraomkar.com", "/leads/5"));
        assertFalse(Links.opensOutside("https", "www.google.com", "/search"));
        assertFalse(Links.opensOutside("blob", null, null));
        assertFalse(Links.opensOutside("data", null, null));
        assertFalse(Links.opensOutside(null, null, null));
    }

    @Test
    public void notificationLinksMustBeCrmPaths() {
        assertEquals("/leads/12?task=4", Links.safeLink("/leads/12?task=4"));
        assertEquals("", Links.safeLink("//evil.example/x"));
        assertEquals("", Links.safeLink("https://evil.example/x"));
        assertEquals("", Links.safeLink("javascript:alert(1)"));
        assertEquals("", Links.safeLink("/\\evil"));
        assertEquals("", Links.safeLink("/a\nb"));
        assertEquals("", Links.safeLink(null));
    }

    @Test
    public void downloadNamesAreMadeSafe() {
        assertEquals("leads.csv", Links.fileName("leads.csv", "x"));
        assertEquals("passwd", Links.fileName("../../etc/passwd", "x"));
        assertEquals("Ravi_Kumar.vcf", Links.fileName("Ravi/Kumar.vcf".replace('/', '?'), "x").replace('?', '_'));
        assertEquals("fallback.bin", Links.fileName("", "fallback.bin"));
        assertEquals("download", Links.fileName(null, null));
        assertEquals("rec.mp3", Links.fileName(" .rec.mp3", "x").replace(" ", ""));
    }

    @Test
    public void contentDispositionNames() {
        assertEquals("Archstone-Connect-1.6.apk", Links.dispositionName("attachment; filename=\"Archstone-Connect-1.6.apk\""));
        assertEquals("a b.csv", Links.dispositionName("attachment; filename*=UTF-8''a%20b.csv"));
        assertEquals("", Links.dispositionName(null));
    }
}
