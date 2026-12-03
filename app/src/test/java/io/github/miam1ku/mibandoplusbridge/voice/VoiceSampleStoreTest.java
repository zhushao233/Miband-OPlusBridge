// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.voice;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public final class VoiceSampleStoreTest {
    @Test public void pruningKeepsTheNewestFiveSamples() throws Exception {
        Path root = Files.createTempDirectory("voice-samples-count");
        File directory = root.toFile();
        for (int index = 0; index < 8; index++) {
            File sample = new File(directory, "voice-" + index + ".raw");
            Files.write(sample.toPath(), new byte[16]);
            assertTrue(sample.setLastModified(1_000L + index));
        }

        assertEquals(3, VoiceSampleStore.prune(directory, 5, 1024 * 1024));
        assertFalse(new File(directory, "voice-0.raw").exists());
        assertFalse(new File(directory, "voice-2.raw").exists());
        assertTrue(new File(directory, "voice-3.raw").exists());
        assertTrue(new File(directory, "voice-7.raw").exists());
    }

    @Test public void pruningAlsoHonoursTheTotalByteBudget() throws Exception {
        Path root = Files.createTempDirectory("voice-samples-bytes");
        File directory = root.toFile();
        for (int index = 0; index < 5; index++) {
            File sample = new File(directory, "voice-" + index + ".raw");
            Files.write(sample.toPath(), new byte[40]);
            assertTrue(sample.setLastModified(2_000L + index));
        }

        assertEquals(3, VoiceSampleStore.prune(directory, 5, 100));
        assertFalse(new File(directory, "voice-2.raw").exists());
        assertTrue(new File(directory, "voice-3.raw").exists());
        assertTrue(new File(directory, "voice-4.raw").exists());
        assertFalse(new File(directory, "voice-1.raw").exists());
    }

    @Test public void savingPrunesOldSamplesAndLimitsOneFile() throws Exception {
        Path root = Files.createTempDirectory("voice-samples-save");
        File directory = root.toFile();
        for (int index = 0; index < 7; index++) {
            File old = new File(directory, "voice-old-" + index + ".raw");
            Files.write(old.toPath(), new byte[60 * 1024]);
            assertTrue(old.setLastModified(1_000L + index));
        }
        byte[] recording = new byte[80 * 1024];

        File saved = VoiceSampleStore.save(directory, recording, 64 * 1024, 9_000L);

        assertNotNull(saved);
        assertEquals(64 * 1024, saved.length());
        assertEquals(0, VoiceSampleStore.prune(directory));
        File[] remaining = directory.listFiles((parent, name) -> name.endsWith(".raw"));
        assertNotNull(remaining);
        assertTrue(remaining.length <= VoiceSampleStore.MAX_FILES);
        long total = 0;
        for (File file : remaining) total += file.length();
        assertTrue(total <= VoiceSampleStore.MAX_TOTAL_BYTES);
    }

    @Test public void clearingRemovesEverySampleAndTheDirectory() throws Exception {
        Path root = Files.createTempDirectory("voice-samples-clear");
        File directory = new File(root.toFile(), "voice-samples");
        assertTrue(directory.mkdirs());
        Files.write(new File(directory, "voice-1.raw").toPath(), new byte[8]);
        Files.write(new File(directory, "voice-2.raw").toPath(), new byte[8]);

        assertEquals(2, VoiceSampleStore.clear(directory));
        assertFalse(directory.exists());
    }
}
