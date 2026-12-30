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
        engine = Engine(this)
    }

    val model by lazy { Model(engine, Online(cacheDir)) { path -> assets.open(path).bufferedReader().use { it.readText() } } }
}
