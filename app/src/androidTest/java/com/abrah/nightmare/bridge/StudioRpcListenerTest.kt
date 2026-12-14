package com.abrah.nightmare.bridge

import android.net.LocalSocket
import android.net.LocalSocketAddress
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StudioRpcListenerTest {
    @Test fun filesystemSocketRoundTripAndCleanup() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val executor=Executors.newSingleThreadExecutor()
        val relay=StudioRpcListener(context.cacheDir)
        val file=File(relay.name)
        try {
            assertTrue("Rendezvous must exist before native launch",file.exists())
            val accepted=executor.submit<Int> {
                relay.server.accept().use { peer ->
                    val value=peer.inputStream.read()
                    peer.outputStream.write(value+1)
                    peer.outputStream.flush()
                    value
                }
            }
            LocalSocket().use { client ->
                client.connect(LocalSocketAddress(relay.name,LocalSocketAddress.Namespace.FILESYSTEM))
                client.soTimeout=5000
                client.outputStream.write(42)
                client.outputStream.flush()
                assertEquals(43,client.inputStream.read())
                assertEquals(42,accepted.get(5,TimeUnit.SECONDS).toInt())
                assertTrue("Rendezvous must survive the initial connection",file.exists())
            }
        } finally {
            relay.close()
            executor.shutdownNow()
        }
        assertFalse(file.exists())
        assertFalse(file.parentFile!!.exists())
    }
}
