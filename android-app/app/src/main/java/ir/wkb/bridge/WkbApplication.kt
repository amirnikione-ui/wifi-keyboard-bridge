package ir.wkb.bridge

import android.app.Application
import ir.wkb.bridge.core.BridgeClient
import ir.wkb.bridge.core.DiscoveryManager

class WkbApplication : Application() {
    lateinit var client: BridgeClient
        private set
    lateinit var discovery: DiscoveryManager
        private set

    override fun onCreate() {
        super.onCreate()
        client = BridgeClient(this)
        discovery = DiscoveryManager(this)
    }
}
