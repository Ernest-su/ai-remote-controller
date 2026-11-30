package ernest.airc

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

fun ModelProfileController(
    store: ModelProfileStore,
    catalog: ModelCatalog,
    scope: CoroutineScope,
): ModelProfileController = ModelProfileController(
    initialSnapshot = try { Result.success(store.read()) } catch (error: Exception) { Result.failure(error) },
    writeSnapshot = { snapshot -> withContext(Dispatchers.IO) { store.write(snapshot) } },
    catalog = catalog,
    scope = scope,
    canonicalUrl = ::canonicalModelUrl,
    closeCatalog = { (catalog as? AutoCloseable)?.close() },
)
