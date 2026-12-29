package ir.wkb.bridge

import android.app.Application
import ir.wkb.bridge.core.BridgeClient
import ir.wkb.bridge.core.DiscoveryManager
import ir.wkb.bridge.core.PhoneBridge
import ir.wkb.bridge.core.TinyAsr
import kotlin.concurrent.thread

class WkbApplication : Application() {
    lateinit var client: BridgeClient
        private set
    lateinit var discovery: DiscoveryManager
        private set
    lateinit var asr: TinyAsr
        private set

    override fun onCreate() {
        super.onCreate()
        asr = TinyAsr(this)
        client = BridgeClient(this)
        client.phone = PhoneBridge(this)
        client.voiceEngine = asr
        discovery = DiscoveryManager(this)
        // Warm up the offline speech model so the mic button answers instantly.
        thread(name = "wkb-asr-load") { asr.load() }
    }
}
