package com.archstone.connect;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class UpdateCheckTest {
    @Test
    public void comparesDottedNumbers() {
        assertTrue(UpdateCheck.compare("1.10", "1.6") > 0);
        assertTrue(UpdateCheck.compare("2.0", "1.6") > 0);
        assertEquals(0, UpdateCheck.compare("1.6", "1.6.0"));
        assertTrue(UpdateCheck.compare("1.5", "1.6") < 0);
        assertEquals(0, UpdateCheck.compare("1.6-beta", "1.6"));
    }

    @Test
    public void newerOnlyWhenTheServerOffersOne() {
        assertTrue(UpdateCheck.isNewer("1.7", "1.6"));
        assertFalse(UpdateCheck.isNewer("1.6", "1.6"));
        assertFalse(UpdateCheck.isNewer("", "1.6"));
        assertFalse(UpdateCheck.isNewer(null, "1.6"));
        assertFalse(UpdateCheck.isNewer("1.5", "1.6"));
    }
}
