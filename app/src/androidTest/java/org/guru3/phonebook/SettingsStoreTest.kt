package org.guru3.phonebook

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class SettingsStoreTest {
    @Test fun optionsAndSyncStatusPersist() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = context.getSharedPreferences("options", android.content.Context.MODE_PRIVATE)
        try {
            val store = SharedSettingsStore(context)
            val wanted = AppSettings("nl", wifiOnly = true, NumberAction.SIP,
                favoriteGroups = true, defaultSort = SortField.NAME)
            store.save(wanted)
            assertEquals(wanted, SharedSettingsStore(context).load())
            store.recordSync(1234, Code.NETWORK)
            assertEquals(SyncStatus(1234, null, Code.NETWORK), store.sync())
            store.recordSync(2345, null)
            assertEquals(SyncStatus(2345, 2345, null), store.sync())
            // Leave the app's own options untouched after this focused persistence check.
            store.save(AppSettings())
        } finally {
            prefs.edit().clear().commit()
        }
    }
}
