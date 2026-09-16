package de.ble1st.appstore

import de.ble1st.appstore.data.CatalogRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogRepositoryTest {
    @Test
    fun `getCatalog liefert noch keine Einträge`() = runBlocking {
        val result = CatalogRepository().getCatalog("https://beispiel.de/appstore")
        assertTrue(result.isSuccess)
        assertTrue(result.getOrThrow().isEmpty())
    }
}
