package ir.wkb.bridge

import android.app.Application
import ir.wkb.bridge.core.BridgeClient
import ir.wkb.bridge.core.DiscoveryManager
import ir.wkb.bridge.core.PhoneBridge
import ir.wkb.bridge.core.LiveVoice
import ir.wkb.bridge.core.TinyAsr
import kotlin.concurrent.thread

class WkbApplication : Application() {
    lateinit var client: BridgeClient
        private set
    lateinit var discovery: DiscoveryManager
        private set
    lateinit var asr: TinyAsr
        private set
    lateinit var liveVoice: LiveVoice
        private set

    override fun onCreate() {
        super.onCreate()
        asr = TinyAsr(this)
        liveVoice = LiveVoice(this, asr)
        client = BridgeClient(this)
        client.phone = PhoneBridge(this)
        client.voiceEngine = asr
        discovery = DiscoveryManager(this)
        // Warm up the offline speech model so the mic button answers instantly.
        thread(name = "wkb-asr-load") { asr.load() }
    }
}
