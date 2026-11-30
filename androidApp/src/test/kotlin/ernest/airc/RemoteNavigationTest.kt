package ernest.airc

import org.junit.Assert.*
import org.junit.Test

class RemoteNavigationTest {
    @Test fun deviceManagementReturnsToThePageThatOpenedIt() {
        for (origin in listOf(RemotePage.REMOTE, RemotePage.MENU, RemotePage.MODEL, RemotePage.APPS)) {
            assertEquals(origin, RemotePage.DEVICES.backDestination(origin))
        }
    }
    @Test fun featurePagesReturnToTheMenuAndMenuReturnsHome() {
        assertEquals(RemotePage.REMOTE, RemotePage.MENU.backDestination(RemotePage.REMOTE))
        for (feature in remoteFeaturePages) {
            assertEquals(RemotePage.MENU, feature.backDestination(RemotePage.REMOTE))
        }
    }
    @Test fun invalidDeviceOriginCannotTrapTheUserOnDevices() {
        assertEquals(RemotePage.REMOTE, RemotePage.DEVICES.backDestination(RemotePage.DEVICES))
    }
    @Test fun remoteTypesAreSeparateFromFeaturesAndReturnThroughPicker() {
        assertEquals(setOf(RemotePage.REMOTE, RemotePage.TOUCHPAD, RemotePage.MOUSE, RemotePage.KEYPAD, RemotePage.MEDIA_CONTROL, RemotePage.GAMEPAD), remoteTypePages)
        assertTrue(remoteFeaturePages.none { it in remoteTypePages })
        remoteTypePages.filter { it != RemotePage.REMOTE }.forEach {
            assertEquals(RemotePage.REMOTE_TYPES, it.backDestination(RemotePage.REMOTE))
            assertEquals(it, RemotePage.DEVICES.backDestination(it))
        }
        assertEquals(RemotePage.REMOTE, RemotePage.REMOTE_TYPES.backDestination(RemotePage.REMOTE))
    }

    @Test fun screenStaysOnOnlyOnConnectedForegroundRemoteAndPreviewPages() {
        val eligible = setOf(RemotePage.REMOTE, RemotePage.TOUCHPAD, RemotePage.MOUSE, RemotePage.KEYPAD,
            RemotePage.MEDIA_CONTROL, RemotePage.GAMEPAD, RemotePage.SCREENSHOT)
        RemotePage.entries.forEach { page ->
            assertEquals(page in eligible, remoteScreenShouldStayOn(page, enabled = true, connected = true, foreground = true))
            assertFalse(remoteScreenShouldStayOn(page, enabled = false, connected = true, foreground = true))
            assertFalse(remoteScreenShouldStayOn(page, enabled = true, connected = false, foreground = true))
            assertFalse(remoteScreenShouldStayOn(page, enabled = true, connected = true, foreground = false))
        }
    }

    @Test fun sharedPickerKeepsSelectedTypeAcrossDevicePage() {
        val navigation = RemoteNavigationState()
        navigation.navigate(RemotePage.REMOTE_TYPES)
        navigation.navigate(RemotePage.TOUCHPAD)
        navigation.navigate(RemotePage.DEVICES)
        navigation.back()
        assertEquals(RemotePage.TOUCHPAD, navigation.page)
        navigation.back()
        assertEquals(RemotePage.REMOTE_TYPES, navigation.page)
        assertEquals(RemotePage.TOUCHPAD, navigation.selectedRemoteType)
        navigation.back()
        assertEquals(RemotePage.REMOTE, navigation.page)
    }

    @Test fun restoredRemoteTypeReturnsToPicker() {
        val navigation = RemoteNavigationState(initialPage = RemotePage.TOUCHPAD)
        navigation.back()
        assertEquals(RemotePage.REMOTE_TYPES, navigation.page)
    }

    @Test fun remoteTypeOpenedFromFeatureMenuReturnsThereAfterVisitingDevicesAndResults() {
        val navigation = RemoteNavigationState(initialPage = RemotePage.MENU)
        navigation.navigate(RemotePage.KEYPAD)
        navigation.navigate(RemotePage.RESULTS)
        navigation.navigate(RemotePage.DEVICES)
        navigation.back()
        assertEquals(RemotePage.RESULTS, navigation.page)
        navigation.back()
        assertEquals(RemotePage.KEYPAD, navigation.page)
        navigation.back()
        assertEquals(RemotePage.MENU, navigation.page)
    }

    @Test fun resultsReturnToTheEntryPageEvenAfterVisitingDevices() {
        for (origin in listOf(RemotePage.REMOTE, RemotePage.MENU)) {
            val navigation = RemoteNavigationState(initialPage = origin)
            navigation.navigate(RemotePage.RESULTS)
            navigation.navigate(RemotePage.DEVICES)
            navigation.back()
            assertEquals(RemotePage.RESULTS, navigation.page)
            navigation.back()
            assertEquals(origin, navigation.page)
        }
    }
}
