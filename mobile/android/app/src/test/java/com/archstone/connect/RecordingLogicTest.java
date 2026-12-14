package com.archstone.connect;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.List;
import org.junit.Test;

public class RecordingLogicTest {
    private static final List<String> ALL = Arrays.asList("CALL_LOG", "AUDIO_OR_FOLDER", "NOTIFICATIONS", "BATTERY", "SERVER", "ALLOWED",
        "FOLDER", "LATEST_CALL", "MATCH", "TEST_UPLOAD", "RULES");

    @Test
    public void folderCardKind() {
        assertEquals(RecordingLogic.FolderCard.MANUAL, RecordingLogic.card("manual", true));
        assertEquals(RecordingLogic.FolderCard.AUTO, RecordingLogic.card("auto", false));
        assertEquals(RecordingLogic.FolderCard.CANDIDATES, RecordingLogic.card("none", true));
        assertEquals(RecordingLogic.FolderCard.NONE, RecordingLogic.card("none", false));
    }

    @Test
    public void fixRouting() {
        assertEquals(RecordingLogic.Fix.PERMISSION, RecordingLogic.fix("REQUEST_PERMISSION", true));
        assertEquals(RecordingLogic.Fix.SETTINGS_PAGE, RecordingLogic.fix("REQUEST_PERMISSION", false));
        assertEquals(RecordingLogic.Fix.FOLDER_PICKER, RecordingLogic.fix("CHOOSE_FOLDER", false));
        assertEquals(RecordingLogic.Fix.OPEN_SETUP, RecordingLogic.fix("FIND_FOLDER_AGAIN", false));
        assertEquals(RecordingLogic.Fix.SETTINGS_PAGE, RecordingLogic.fix("OPEN_BATTERY_SETTINGS", false));
        assertEquals(RecordingLogic.Fix.CONNECT, RecordingLogic.fix("SIGN_IN", false));
        assertEquals(RecordingLogic.Fix.RETRY, RecordingLogic.fix("RETRY", false));
        assertEquals(RecordingLogic.Fix.NONE, RecordingLogic.fix("NONE", false));
        assertEquals(RecordingLogic.Fix.NONE, RecordingLogic.fix(null, false));
    }

    @Test
    public void rerunAfterAFixIncludesLaterStepsThatBuildOnIt() {
        assertEquals(Arrays.asList("AUDIO_OR_FOLDER", "FOLDER", "LATEST_CALL", "MATCH", "TEST_UPLOAD"), RecordingLogic.rerunFrom("AUDIO_OR_FOLDER", ALL));
        assertEquals(Arrays.asList("SERVER", "ALLOWED", "TEST_UPLOAD"), RecordingLogic.rerunFrom("SERVER", ALL));
        assertEquals(Arrays.asList("BATTERY"), RecordingLogic.rerunFrom("BATTERY", ALL));
        // Test upload switched off: not run again.
        assertEquals(Arrays.asList("MATCH"), RecordingLogic.rerunFrom("MATCH", Arrays.asList("CALL_LOG", "MATCH")));
    }

    @Test
    public void summaryLines() {
        assertTrue(RecordingLogic.summary(Arrays.asList(null, null), false).startsWith("Checks each step"));
        assertEquals("Checking… 1 of 2", RecordingLogic.summary(Arrays.asList("OK", null), true));
        assertTrue(RecordingLogic.summary(Arrays.asList("OK", "INFO"), false).startsWith("All good"));
        assertEquals("1 step needs a fix, 1 warning.", RecordingLogic.summary(Arrays.asList("FAIL", "WARN", "OK"), false));
    }

    @Test
    public void verdictWordsComeFromTheCrmAnswer() {
        assertTrue(RecordingLogic.verdict("compatible").contains("works with"));
        assertTrue(RecordingLogic.verdict("not_compatible").contains("does not work"));
        assertEquals("Sent to your admin.", RecordingLogic.verdict(""));
    }
}
