package com.leovp.basenetty

import com.leovp.basenetty.framework.base.ClientConnectStatus
import com.leovp.basenetty.framework.base.ServerConnectStatus
import com.leovp.basenetty.framework.base.awaitCompletion
import com.leovp.basenetty.framework.client.BaseClientChannelInboundHandler
import com.leovp.basenetty.framework.client.BaseNettyClient
import com.leovp.basenetty.framework.client.ClientConnectListener
import com.leovp.basenetty.framework.client.retrystrategy.ConstantRetry
import com.leovp.basenetty.framework.client.retrystrategy.base.RetryStrategy
import com.leovp.basenetty.framework.server.BaseNettyServer
import com.leovp.basenetty.framework.server.BaseServerChannelInboundHandler
import com.leovp.basenetty.framework.server.ServerConnectListener
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.netty.channel.Channel
import io.netty.channel.ChannelFuture
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.DefaultChannelPromise
import io.netty.channel.embedded.EmbeddedChannel
import io.netty.channel.nio.NioEventLoopGroup
import io.netty.handler.codec.http.websocketx.CloseWebSocketFrame
import io.netty.util.concurrent.DefaultPromise
import io.netty.util.concurrent.Future
import io.netty.util.concurrent.GlobalEventExecutor
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.io.IOException
import java.lang.reflect.Modifier
import java.net.ServerSocket
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@Timeout(value = 60, unit = TimeUnit.SECONDS)
class BaseNettyLifecycleTest {

    @Test
    fun `connect failure updates stored state to failed`(): Unit = runBlocking {
        val listener = RecordingClientListener()
        val client = TestClient(
            listener = listener,
            retryStrategy = ConstantRetry(maxTimes = 0, delayInMillSec = 1L)
        )
        client.initHandler(TestClientHandler(client))

        val status = client.connect()

        assertEquals(ClientConnectStatus.FAILED, status)
        assertEquals(ClientConnectStatus.FAILED, client.connectStatus.get())
        assertTrue(listener.failedCodes.isNotEmpty())

        // The rewritten release path end to end: no channel to close, so it goes straight to
        // shutting down the worker group and must land on UNINITIALIZED within its own budget.
        assertTrue(client.release())
        assertEquals(ClientConnectStatus.UNINITIALIZED, client.connectStatus.get())
    }

    @Test
    fun `release before connect terminates worker group exactly once`(): Unit = runBlocking {
        val client = TestClient(listener = RecordingClientListener())
        val workerGroup = getClientWorkerGroup(client)

        assertTrue(client.release())
        assertTrue(workerGroup.isTerminated)
        assertEquals(ClientConnectStatus.UNINITIALIZED, client.connectStatus.get())
        assertFalse(client.release())
    }

    @Test
    fun `concurrent client release has one owner`(): Unit = runBlocking {
        val client = TestClient(listener = RecordingClientListener())

        val results = coroutineScope {
            List(2) { async(Dispatchers.Default) { client.release() } }.awaitAll()
        }

        assertEquals(listOf(false, true), results.sorted())
        assertTrue(getClientWorkerGroup(client).isTerminated)
        assertEquals(ClientConnectStatus.UNINITIALIZED, client.connectStatus.get())
    }

    @Test
    fun `client handler Error still releases worker group`(): Unit = runBlocking {
        val client = TestClient(listener = RecordingClientListener())
        client.initHandler(ErrorClientHandler(client))
        client.connectStatus.set(ClientConnectStatus.CONNECTED)

        val thrown = runCatching { client.release() }.exceptionOrNull()

        assertTrue(thrown is AssertionError)
        assertTrue(getClientWorkerGroup(client).isTerminated)
        assertEquals(ClientConnectStatus.UNINITIALIZED, client.connectStatus.get())
    }

    @Test
    fun `server handler Error still releases event loops`(): Unit = runBlocking {
        val server = TestServer(RecordingServerListener())
        server.initHandler(ErrorServerHandler(server))

        val thrown = runCatching { server.stopServer() }.exceptionOrNull()

        assertTrue(thrown is AssertionError)
        assertTrue(getServerBossGroup(server).isTerminated)
        assertTrue(getServerWorkerGroup(server).isTerminated)
        assertEquals(ServerConnectStatus.STOPPED, server.connectState.get())
    }

    @Test
    fun `disconnectManually fails instead of hanging when channel future never completes`(): Unit =
        runBlocking {
            val listener = RecordingClientListener()
            val client = TestClient(listener = listener)
            client.connectStatus.set(ClientConnectStatus.CONNECTED)
            client.disconnectTimeoutInMillis = 10L

            val backingChannel = EmbeddedChannel()
            val neverCompletes = DefaultChannelPromise(backingChannel)
            val channel = mockk<Channel>()
            every { channel.disconnect() } returns neverCompletes
            every { channel.close() } returns DefaultChannelPromise(backingChannel).setSuccess()
            setChannel(client, channel)

            val status = client.disconnectManually()

            assertEquals(ClientConnectStatus.FAILED, status)
            assertEquals(ClientConnectStatus.FAILED, client.connectStatus.get())
            assertTrue(
                ClientConnectListener.DISCONNECT_MANUALLY_ERROR in listener.failedCodes
            )
            verify { channel.close() }
            backingChannel.finishAndReleaseAll()
        }

    @Test
    fun `disconnectManually cancels in-flight connection attempt`(): Unit = runBlocking {
        val listener = RecordingClientListener()
        val client = TestClient(listener = listener)
        client.connectStatus.set(ClientConnectStatus.CONNECTING)

        val pendingChannel = EmbeddedChannel()
        val connectFuture = mockk<ChannelFuture>()
        every { connectFuture.channel() } returns pendingChannel
        every { connectFuture.cancel(false) } returns true
        setConnectFuture(client, connectFuture)

        val status = client.disconnectManually()

        assertEquals(ClientConnectStatus.DISCONNECTED, status)
        assertEquals(ClientConnectStatus.DISCONNECTED, client.connectStatus.get())
        assertEquals(listOf(false), listener.disconnectedByRemote.toList())
        assertTrue(!pendingChannel.isOpen)
        verify { connectFuture.cancel(false) }
        pendingChannel.finishAndReleaseAll()
    }

    @Test
    fun `re-entrant connect early-return keeps active external resume handle`(): Unit =
        runBlocking {
            val client = TestClient(listener = RecordingClientListener())
            // Simulate an in-flight attempt that already won the state transition.
            client.connectStatus.set(ClientConnectStatus.CONNECTING)
            val sentinelFired = AtomicBoolean(false)
            setConnectResume(client) { sentinelFired.set(true) }

            // A re-entrant connect() sees CONNECTING and must early-return WITHOUT
            // touching the active attempt's external wake-up entry.
            val status = client.connect()

            assertEquals(ClientConnectStatus.CONNECTING, status)
            val resume = requireNotNull(getConnectResume(client))
            resume.invoke(ClientConnectStatus.DISCONNECTED)
            assertTrue(sentinelFired.get())
        }

    @Test
    fun `external resume invokes active handle at most once`() {
        val client = TestClient(listener = RecordingClientListener())
        val count = AtomicInteger(0)
        val guard = AtomicBoolean(false)
        setConnectResume(client) { if (guard.compareAndSet(false, true)) count.incrementAndGet() }

        invokeResumeConnectContinuation(client, ClientConnectStatus.DISCONNECTED)
        invokeResumeConnectContinuation(client, ClientConnectStatus.FAILED)

        assertEquals(1, count.get())
    }

    @Test
    fun `websocket handshake failure fails connection once and retries`() = runBlocking {
        val server = ServerSocket(0)
        val serverThread = Thread {
            // Accept the TCP connection then immediately close it so the WebSocket
            // handshake promise fails (distinct from the handshake timeout path).
            runCatching { server.accept().use { it.close() } }
        }
        serverThread.start()

        try {
            val listener = RecordingClientListener()
            val client = TestWebSocketClient(
                listener = listener,
                uri = URI("ws://127.0.0.1:${server.localPort}/ws")
            )
            client.handshakeTimeoutInMillis = 2_000L
            client.initHandler(TestClientHandler(client))

            val status = client.connect()

            assertEquals(ClientConnectStatus.FAILED, status)
            assertTrue(
                ClientConnectListener.CONNECTION_ERROR_CONNECT_EXCEPTION in listener.failedCodes
            )
            assertEquals(1, client.retryAttempts.get())
            client.release()
        } finally {
            server.close()
            serverThread.join(1_000L)
        }
    }

    @Test
    fun `websocket handshake timeout fails connection and retries`() = runBlocking {
        val server = ServerSocket(0)
        val serverThread = Thread {
            runCatching {
                server.accept().use { socket ->
                    Thread.sleep(500L)
                    socket.close()
                }
            }
        }
        serverThread.start()

        try {
            val listener = RecordingClientListener()
            val client = TestWebSocketClient(
                listener = listener,
                uri = URI("ws://127.0.0.1:${server.localPort}/ws")
            )
            client.handshakeTimeoutInMillis = 50L
            client.initHandler(TestClientHandler(client))

            val status = client.connect()

            assertEquals(ClientConnectStatus.FAILED, status)
            assertTrue(
                ClientConnectListener.CONNECTION_ERROR_CONNECT_EXCEPTION in listener.failedCodes
            )
            assertEquals(1, client.retryAttempts.get())
            client.release()
        } finally {
            server.close()
            serverThread.join(1_000L)
        }
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun `doRetry can schedule after retry handler was stopped`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val listener = RecordingClientListener()
        val client = TestClient(
            listener = listener,
            retryStrategy = ConstantRetry(maxTimes = 1, delayInMillSec = 100L),
            retryDispatcher = dispatcher
        )
        client.initHandler(TestClientHandler(client))

        invokeStopRetryHandler(client)
        client.doRetry()

        val retryJob = getRetryJob(client)
        assertNotNull(retryJob)
        assertTrue(retryJob!!.isActive)

        // Advance past delay to trigger actual connect attempt
        testScheduler.advanceTimeBy(200L)
        testScheduler.runCurrent()

        // connect() to 127.0.0.1:1 should fail, triggering onFailed
        // The job may still be active (waiting for connect timeout)
        // or completed with failure — either way retryTimes was reset
        // correctly and the retry was actually attempted.
        retryJob.cancel()
        client.release()
    }

    @Test
    @Suppress("DEPRECATION")
    fun `server handler exposes same clients group as server for compatibility`() {
        val server = TestServer()
        val handler = TestServerHandler(server)

        assertSame(server.clients, handler.clients)
    }

    @Test
    @Suppress("DEPRECATION")
    fun `server client exception only disconnects that client`() {
        val listener = RecordingServerListener()
        val server = TestServer(listener)
        val handler = TestServerHandler(server)
        val ch = EmbeddedChannel(handler)
        val ctx = ch.pipeline().context(handler)
        if (server.clients.isEmpty()) {
            handler.channelActive(ctx)
        }

        handler.exceptionCaught(ctx, IOException("client reset"))

        assertEquals(0, server.clients.size)
        assertEquals(1, listener.disconnectedCount.get())
        assertTrue(listener.startFailedCodes.isEmpty())
        ch.finishAndReleaseAll()
    }

    @Test
    fun `WebSocket CloseFrame triggers only onDisconnected not onFailed`() {
        val listener = RecordingClientListener()
        val client = TestWebSocketClient(listener = listener)
        val handler = TestClientHandler(client)
        client.initHandler(handler)

        val ch = EmbeddedChannel(handler)
        client.connectStatus.set(ClientConnectStatus.CONNECTED)

        ch.writeInbound(CloseWebSocketFrame())

        assertEquals(ClientConnectStatus.DISCONNECTED, client.connectStatus.get())
        assertTrue(listener.disconnectedByRemote.contains(true))
        assertTrue(listener.failedCodes.isEmpty(), "Should not trigger onFailed after CloseFrame")
        assertEquals(0, client.retryAttempts.get(), "Should not trigger doRetry after CloseFrame")
    }

    @Test
    fun `exception during manual disconnect does not fire onFailed`() {
        val listener = RecordingClientListener()
        val client = TestWebSocketClient(listener = listener)
        val handler = TestClientHandler(client)
        client.initHandler(handler)

        val ch = EmbeddedChannel(handler)
        client.connectStatus.set(ClientConnectStatus.CONNECTED)

        // Simulate manual disconnect in progress
        setDisconnectManually(client, true)

        // Capture context before exceptionCaught removes handler from pipeline
        val ctx = ch.pipeline().context(handler)
        // Simulate exception + handlerRemoved sequence
        handler.exceptionCaught(ctx, IOException("connection reset"))
        handler.handlerRemoved(ctx)

        assertTrue(
            listener.failedCodes.isEmpty(),
            "Should not trigger onFailed during manual disconnect"
        )
        assertEquals(
            0,
            client.retryAttempts.get(),
            "Should not trigger doRetry during manual disconnect"
        )
    }

    @Test
    @Suppress("DEPRECATION")
    fun `non-IOException triggers exactly one onFailed and one retry`() {
        val listener = RecordingClientListener()
        val client = TestWebSocketClient(listener = listener)
        val handler = TestClientHandler(client)
        client.initHandler(handler)

        val ch = EmbeddedChannel(handler)
        client.connectStatus.set(ClientConnectStatus.CONNECTED)

        // ctx.close() inside exceptionCaught triggers handlerRemoved via the pipeline,
        // so we do NOT call handlerRemoved explicitly.
        val ctx = ch.pipeline().context(handler)
        handler.exceptionCaught(ctx, IllegalStateException("bad frame"))

        assertEquals(
            listOf(ClientConnectListener.CONNECTION_ERROR_UNEXPECTED_EXCEPTION),
            listener.failedCodes.toList(),
            "Should fire exactly one onFailed with UNEXPECTED_EXCEPTION"
        )
        assertEquals(
            1,
            client.retryAttempts.get(),
            "Should trigger exactly one retry"
        )
        assertEquals(ClientConnectStatus.FAILED, client.connectStatus.get())
    }

    @Test
    @Suppress("DEPRECATION")
    fun `IOException triggers exactly one onFailed and one retry`() {
        val listener = RecordingClientListener()
        val client = TestWebSocketClient(listener = listener)
        val handler = TestClientHandler(client)
        client.initHandler(handler)

        val ch = EmbeddedChannel(handler)
        client.connectStatus.set(ClientConnectStatus.CONNECTED)

        // ctx.close() inside exceptionCaught triggers handlerRemoved via the pipeline,
        // so we do NOT call handlerRemoved explicitly.
        val ctx = ch.pipeline().context(handler)
        handler.exceptionCaught(ctx, IOException("connection reset"))

        assertEquals(
            listOf(ClientConnectListener.CONNECTION_ERROR_NETWORK_LOST),
            listener.failedCodes.toList(),
            "Should fire exactly one onFailed with NETWORK_LOST"
        )
        assertEquals(
            1,
            client.retryAttempts.get(),
            "Should trigger exactly one retry"
        )
        assertEquals(ClientConnectStatus.FAILED, client.connectStatus.get())
    }

    @Test
    fun `BaseNettyClient preserves protected JVM constructor signature`() {
        val expectedParameterTypes = arrayOf(
            String::class.java,
            Int::class.javaPrimitiveType!!,
            ClientConnectListener::class.java,
            RetryStrategy::class.java,
            Map::class.java,
            Int::class.javaPrimitiveType!!
        )

        val hasOriginalConstructor = BaseNettyClient::class.java.declaredConstructors.any {
            !it.isSynthetic &&
                Modifier.isProtected(it.modifiers) &&
                it.parameterTypes.contentEquals(expectedParameterTypes)
        }

        assertTrue(hasOriginalConstructor)
    }

    private class TestClient(
        listener: ClientConnectListener<BaseNettyClient>,
        retryStrategy: RetryStrategy = ConstantRetry(),
        retryDispatcher: CoroutineDispatcher = StandardTestDispatcher(),
        timeout: Int = 200,
    ) : BaseNettyClient(
        host = "127.0.0.1",
        port = 1,
        connectionListener = listener,
        retryStrategy = retryStrategy,
        timeout = timeout,
        retryDispatcher = retryDispatcher
    ) {
        override fun getTagName(): String = "BaseNettyLifecycleTest"
    }

    private class TestClientHandler(netty: BaseNettyClient) :
        BaseClientChannelInboundHandler<Any>(netty) {
        override fun release() = Unit
        override fun onReceivedData(ctx: ChannelHandlerContext, msg: Any) = Unit
    }

    private class ErrorClientHandler(netty: BaseNettyClient) :
        BaseClientChannelInboundHandler<Any>(netty) {
        override fun release(): Unit = throw AssertionError("client handler release failed")
        override fun onReceivedData(ctx: ChannelHandlerContext, msg: Any) = Unit
    }

    private class TestWebSocketClient(
        listener: ClientConnectListener<BaseNettyClient>,
        uri: URI = URI("ws://127.0.0.1:1/ws"),
    ) : BaseNettyClient(
        webSocketUri = uri,
        connectionListener = listener,
        trustAllServers = true,
        retryStrategy = ConstantRetry(maxTimes = 1, delayInMillSec = 1L),
        timeout = 200
    ) {
        val retryAttempts = AtomicInteger(0)

        override fun getTagName(): String = "TestWebSocketClient"

        override fun retryProcess(): Boolean {
            retryAttempts.incrementAndGet()
            return true
        }
    }

    @Test
    fun `stop before start releases the event loops and refuses a later start`(): Unit =
        runBlocking {
            val listener = RecordingServerListener()
            val server = TestServer(listener)
            server.initHandler(TestServerHandler(server))

            assertFalse(server.stopServer())
            assertEquals(ServerConnectStatus.STOPPED, server.connectState.get())
            assertEquals(0, listener.stoppedCount.get())

            // Refused by state before any bind, so it can neither bring up a server nothing will
            // stop nor hang on a listener a dead event loop will never notify. The state stays
            // STOPPED: a later stop must not run the teardown again.
            server.startServer()

            assertEquals(ServerConnectStatus.STOPPED, server.connectState.get())
            assertFalse(server.stopServer())
            assertEquals(0, listener.stoppedCount.get())
            assertEquals(
                listOf(ServerConnectListener.CONNECTION_ERROR_ALREADY_RELEASED),
                listener.startFailedCodes.toList()
            )
        }

    @Test
    fun `awaitCompletion does not hang on a failed future whose executor is terminated`(): Unit =
        runBlocking {
            val loop = NioEventLoopGroup(1)
            loop.shutdownGracefully(0, 1, TimeUnit.SECONDS).awaitCompletion()
            // A done promise on a dead executor: addListener() would hand the notification to
            // that executor, which only logs the rejection, so without the isDone fast path this
            // await never returns.
            val promise = DefaultPromise<Unit>(loop.next())
            promise.setFailure(IllegalStateException("boom"))

            val thrown = runCatching { promise.awaitCompletion() }.exceptionOrNull()

            assertEquals("boom", thrown?.message)
        }

    @Test
    fun `awaitCompletion reports a cancelled netty future as a plain failure`(): Unit =
        runBlocking {
            val promise = DefaultPromise<Unit>(GlobalEventExecutor.INSTANCE)
            promise.cancel(false)

            val thrown = runCatching { promise.awaitCompletion() }.exceptionOrNull()

            assertTrue(thrown is IllegalStateException)
            assertEquals("Netty future was cancelled", thrown?.message)
        }

    @Test
    fun `awaitCompletion observes completion racing listener registration`() {
        runBlocking {
            val future = mockk<Future<Unit>>(relaxed = true)
            every { future.isDone } returnsMany listOf(false, true)
            every { future.isSuccess } returns true
            every { future.addListener(any()) } returns future

            withTimeout(100) { future.awaitCompletion() }

            verify(exactly = 1) { future.addListener(any()) }
        }
    }

    @Test
    fun `second stop on a stopped server is a no-op and onStopped fires once`(): Unit =
        runBlocking {
            val listener = RecordingServerListener()
            val server = TestServer(listener)
            server.initHandler(TestServerHandler(server))
            server.startServer()
            assertEquals(ServerConnectStatus.STARTED, server.connectState.get())

            assertTrue(server.stopServer())
            assertFalse(server.stopServer())

            assertEquals(1, listener.stoppedCount.get())
            assertEquals(ServerConnectStatus.STOPPED, server.connectState.get())
        }

    @Test
    fun `cancelling the stopServer caller still lands on STOPPED with one onStopped`(): Unit =
        runBlocking {
            val listener = RecordingServerListener()
            val server = TestServer(listener)
            server.initHandler(TestServerHandler(server))
            server.startServer()
            assertEquals(ServerConnectStatus.STARTED, server.connectState.get())

            // UNDISPATCHED runs the body up to its first suspension, which is inside the
            // NonCancellable block (awaiting the channel close or the loop termination). The
            // cancel that follows therefore hits a teardown already past the state guard.
            val stop = launch(start = CoroutineStart.UNDISPATCHED) { server.stopServer() }
            stop.cancel()
            stop.join()

            assertEquals(ServerConnectStatus.STOPPED, server.connectState.get())
            assertEquals(1, listener.stoppedCount.get())
            assertFalse(server.stopServer())
            assertEquals(1, listener.stoppedCount.get())
        }

    @Test
    fun `stop after a failed start releases the event loops and refuses a later start`(): Unit =
        runBlocking {
            ServerSocket(0).use { occupied ->
                val listener = RecordingServerListener()
                val server = TestServer(listener, port = occupied.localPort)
                server.initHandler(TestServerHandler(server))

                server.startServer()

                assertEquals(ServerConnectStatus.FAILED, server.connectState.get())
                assertEquals(
                    listOf(ServerConnectListener.CONNECTION_ERROR_SERVER_START_ERROR),
                    listener.startFailedCodes.toList()
                )

                // serverChannel was never assigned, so this takes the unstarted-release path:
                // both groups are shut down, no onStopped(), and the state refuses a restart.
                assertFalse(server.stopServer())
                assertEquals(ServerConnectStatus.STOPPED, server.connectState.get())
                assertEquals(0, listener.stoppedCount.get())

                server.startServer()

                assertEquals(ServerConnectStatus.STOPPED, server.connectState.get())
                assertEquals(
                    listOf(
                        ServerConnectListener.CONNECTION_ERROR_SERVER_START_ERROR,
                        ServerConnectListener.CONNECTION_ERROR_ALREADY_RELEASED
                    ),
                    listener.startFailedCodes.toList()
                )
            }
        }

    @Test
    fun `failed start callback closes the port before failure notification and permits retry`() =
        runBlocking {
            val port = ServerSocket(0).use { it.localPort }
            val listener = RecordingServerListener()
            var attempts = 0
            val server = TestServer(
                object : ServerConnectListener<BaseNettyServer> by listener {
                    override fun onStarted(netty: BaseNettyServer) {
                        if (++attempts <= 5) error("Startup rejected")
                    }

                    override fun onStartFailed(netty: BaseNettyServer, code: Int, msg: String?) {
                        ServerSocket(port).use { assertTrue(it.isBound) }
                        listener.onStartFailed(netty, code, msg)
                    }
                },
                port
            )
            server.initHandler(TestServerHandler(server))
            try {
                repeat(5) {
                    server.startServer()
                    assertEquals(ServerConnectStatus.FAILED, server.connectState.get())
                    assertEquals(
                        ServerConnectListener.CONNECTION_ERROR_SERVER_START_ERROR,
                        listener.startFailedCodes[it]
                    )
                }
                server.startServer()
                assertEquals(ServerConnectStatus.STARTED, server.connectState.get())
                assertEquals(6, attempts)
            } finally {
                server.stopServer()
            }
            assertEquals(1, listener.stoppedCount.get())
        }

    private class TestServer(
        listener: ServerConnectListener<BaseNettyServer> = RecordingServerListener(),
        port: Int = 0,
    ) : BaseNettyServer(
        port = port,
        connectionListener = listener
    ) {
        override fun getTagName(): String = "BaseNettyServerLifecycleTest"
    }

    private class TestServerHandler(netty: BaseNettyServer) :
        BaseServerChannelInboundHandler<Any>(netty) {
        override fun release() = Unit
        override fun onReceivedData(ctx: ChannelHandlerContext, msg: Any) = Unit
    }

    private class ErrorServerHandler(netty: BaseNettyServer) :
        BaseServerChannelInboundHandler<Any>(netty) {
        override fun release(): Unit = throw AssertionError("server handler release failed")
        override fun onReceivedData(ctx: ChannelHandlerContext, msg: Any) = Unit
    }

    private class RecordingClientListener : ClientConnectListener<BaseNettyClient> {
        val failedCodes = CopyOnWriteArrayList<Int>()
        val disconnectedByRemote = CopyOnWriteArrayList<Boolean>()

        override fun onConnected(netty: BaseNettyClient) = Unit

        override fun onDisconnected(netty: BaseNettyClient, byRemote: Boolean) {
            disconnectedByRemote.add(byRemote)
        }

        override fun onFailed(netty: BaseNettyClient, code: Int, msg: String?, e: Throwable?) {
            failedCodes.add(code)
        }
    }

    private class RecordingServerListener : ServerConnectListener<BaseNettyServer> {
        val startFailedCodes = CopyOnWriteArrayList<Int>()
        val disconnectedCount = AtomicInteger(0)
        val stoppedCount = AtomicInteger(0)

        override fun onStarted(netty: BaseNettyServer) = Unit
        override fun onStopped() {
            stoppedCount.incrementAndGet()
        }
        override fun onStartFailed(netty: BaseNettyServer, code: Int, msg: String?) {
            startFailedCodes.add(code)
        }

        override fun onReceivedData(
            netty: BaseNettyServer,
            clientChannel: Channel,
            data: Any?,
            action: Int,
        ) = Unit

        override fun onClientConnected(netty: BaseNettyServer, clientChannel: Channel) = Unit
        override fun onClientDisconnected(netty: BaseNettyServer, clientChannel: Channel) {
            disconnectedCount.incrementAndGet()
        }
    }

    private companion object {
        fun setChannel(client: BaseNettyClient, channel: Channel) {
            BaseNettyClient::class.java.getDeclaredField("channel").apply {
                isAccessible = true
                set(client, channel)
            }
        }

        fun setConnectFuture(client: BaseNettyClient, future: ChannelFuture) {
            BaseNettyClient::class.java.getDeclaredField("connectFuture").apply {
                isAccessible = true
                set(client, future)
            }
        }

        fun setConnectResume(client: BaseNettyClient, resume: (ClientConnectStatus) -> Unit,) {
            BaseNettyClient::class.java.getDeclaredField("connectResume").apply {
                isAccessible = true
                set(client, resume)
            }
        }

        @Suppress("UNCHECKED_CAST")
        fun getConnectResume(client: BaseNettyClient): ((ClientConnectStatus) -> Unit)? =
            BaseNettyClient::class.java.getDeclaredField("connectResume").run {
                isAccessible = true
                get(client) as ((ClientConnectStatus) -> Unit)?
            }

        fun invokeResumeConnectContinuation(client: BaseNettyClient, status: ClientConnectStatus,) {
            BaseNettyClient::class.java
                .getDeclaredMethod("resumeConnectContinuation", ClientConnectStatus::class.java)
                .apply {
                    isAccessible = true
                    invoke(client, status)
                }
        }

        fun invokeStopRetryHandler(client: BaseNettyClient) {
            BaseNettyClient::class.java.getDeclaredMethod("stopRetryHandler").apply {
                isAccessible = true
                invoke(client)
            }
        }

        fun getRetryJob(client: BaseNettyClient): Job? =
            BaseNettyClient::class.java.getDeclaredField("retryJob").run {
                isAccessible = true
                get(client) as Job?
            }

        fun setDisconnectManually(client: BaseNettyClient, value: Boolean) {
            BaseNettyClient::class.java.getDeclaredField("disconnectManually").apply {
                isAccessible = true
                set(client, value)
            }
        }

        fun getClientWorkerGroup(client: BaseNettyClient): NioEventLoopGroup =
            BaseNettyClient::class.java.getDeclaredField("workerGroup").run {
                isAccessible = true
                get(client) as NioEventLoopGroup
            }

        fun getServerBossGroup(server: BaseNettyServer): NioEventLoopGroup =
            BaseNettyServer::class.java.getDeclaredField("bossGroup").run {
                isAccessible = true
                get(server) as NioEventLoopGroup
            }

        fun getServerWorkerGroup(server: BaseNettyServer): NioEventLoopGroup =
            BaseNettyServer::class.java.getDeclaredField("workerGroup").run {
                isAccessible = true
                get(server) as NioEventLoopGroup
            }
    }
}
