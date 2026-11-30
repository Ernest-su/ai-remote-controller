package ernest.airc

import kotlin.test.*

class TargetMediaFormatTest {
    @Test fun previewRequiresBothOpeningAndClosingAResource() {
        assertFalse(filePreviewSupported(emptyList()))
        assertFalse(filePreviewSupported(listOf("files.preview")))
        assertFalse(filePreviewSupported(listOf("files.preview_close")))
        assertTrue(filePreviewSupported(listOf("files.preview", "files.preview_close")))
    }

    @Test fun aacCanBePreviewedAndSentToTargetPlayer() {
        for (name in listOf("recording.aac","recording.AAC")) {
            assertTrue(isTargetMedia(name))
            assertEquals(FilePreviewKind.AUDIO,filePreviewKind(TargetFileEntry(name,"file")))
        }
        assertFalse(isTargetMedia("recording.aac.txt"))
        assertFalse(isTargetMedia("recording.apk"))
    }
}
