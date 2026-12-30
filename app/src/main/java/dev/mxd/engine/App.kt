package dev.mxd.engine

import android.app.Application
import dev.mxd.engine.core.Engine
import dev.mxd.engine.core.Online
import dev.mxd.engine.ui.Model

open class App : Application() {
    lateinit var engine: Engine
        private set

    override fun onCreate() {
        super.onCreate()
        // How many connections to one server are kept for the next request. The searches make many small ones.
        System.setProperty("http.maxConnections", "12")
        engine = Engine(this)
    }

    val model by lazy { Model(engine, Online(cacheDir)) { path -> assets.open(path).bufferedReader().use { it.readText() } } }
}
