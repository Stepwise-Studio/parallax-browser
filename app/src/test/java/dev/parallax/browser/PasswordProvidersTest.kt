package dev.parallax.browser

import org.junit.Assert.assertEquals
import org.junit.Test

class PasswordProvidersTest {
    @Test fun unavailableBeatsAnInconsistentEnabledSignal() {
        for (enabled in listOf(false, true)) {
            assertEquals(AutofillAvailability.Unavailable, autofillAvailability(false, false, enabled))
        }
    }

    @Test fun reportsAndroidAutofillStateWhenSupported() {
        assertEquals(AutofillAvailability.Disabled, autofillAvailability(false, true, false))
        assertEquals(AutofillAvailability.Enabled, autofillAvailability(false, true, true))
    }

    @Test fun neverAdvertisesAutofillInPrivateBrowsing() {
        for (supported in listOf(false, true)) for (enabled in listOf(false, true)) {
            assertEquals(AutofillAvailability.PrivateSession, autofillAvailability(true, supported, enabled))
        }
    }
}
