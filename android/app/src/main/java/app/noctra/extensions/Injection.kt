package app.noctra.extensions

import android.app.Application
import android.content.Context
import eu.kanade.tachiyomi.network.JavaScriptEngine
import eu.kanade.tachiyomi.network.NetworkHelper
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.protobuf.ProtoBuf
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.addSingleton
import uy.kohesive.injekt.api.addSingletonFactory

/**
 * What extensions get from Injekt, as in Mihon: `Injekt.get<Application>()` for their
 * settings, the network client, a JSON reader and so on.
 */
object Injection {
    @Volatile
    private var done = false

    @OptIn(ExperimentalSerializationApi::class)
    @Synchronized
    fun register(context: Context, network: NetworkHelper) {
        if (done) return
        val app = context.applicationContext as Application
        Injekt.addSingleton<Application>(app)
        Injekt.addSingleton<Context>(app)
        Injekt.addSingleton<NetworkHelper>(network)
        Injekt.addSingletonFactory { Json { ignoreUnknownKeys = true; explicitNulls = false } }
        Injekt.addSingletonFactory<ProtoBuf> { ProtoBuf }
        Injekt.addSingletonFactory { JavaScriptEngine(app) }
        done = true
    }
}
