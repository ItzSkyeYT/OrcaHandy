package dev.skye.orcahandy.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.util.Log
import dev.skye.orcahandy.app.media.ClipRecorder
import dev.skye.orcahandy.app.media.FrameGrabber
import dev.skye.orcahandy.app.media.TimelapseEncoder
import dev.skye.orcahandy.app.ui.isOrcaHandyCam
import dev.skye.orcahandy.core.lan.camera.AccessUnit
import dev.skye.orcahandy.core.lan.camera.CameraException
import dev.skye.orcahandy.core.lan.camera.CameraListener
import dev.skye.orcahandy.core.lan.camera.RtspCameraClient
import dev.skye.orcahandy.core.lan.camera.VideoFormat
import java.io.File

/**
 * Debug builds only. Exercises the camera media pipeline against the first
 * printer added by IP address, with no screen involved:
 *
 *     adb shell am broadcast -n dev.skye.orcahandy/dev.skye.orcahandy.app.DebugMediaReceiver
 *
 * Three pictures (FrameGrabber) become a timelapse (TimelapseEncoder), and
 * four seconds of stream become a clip (ClipRecorder). Results go to logcat
 * (tag OrcaMediaTest); every file is deleted afterwards.
 *
 * With `--es mode remote` it opens the first OrcaHandy Cam's link through the internet (Nostr
 * relays and WebRTC), even when the Cam answers at home, for 30 s, and logs each step and the
 * pictures that arrived (tag OrcaMediaTest; nothing about the camera's address or password).
 *
 * With `--es mode remotetimelapses` it reads the first Cam's timelapses through that internet link (the fetch away
 * from home): its list, then every video of the job named by `--es job ID` (or the first ready one), a megabyte at a
 * time, each checked against the size the list gives. Read only: nothing is saved or deleted on either side.
 *
 * With `--es mode cloudfiles` it opens the first account printer's file service through Bambu's tunnel, lists its
 * timelapses and downloads the newest one (`--ez download false`: the list only), logging names, sizes and the time it
 * took. Read only: nothing is saved or deleted.
 *
 * With `--es mode spoolwarning` it posts the "Spool running low" notification with sample spools (#16).
 *
 * With `--es mode cloud` it instead opens the first account printer's camera
 * through Bambu Cloud (Bambu's camera library under the emulator) for 20 s
 * and logs what arrived (counts and sizes only).
 */
class DebugMediaReceiver : BroadcastReceiver() {
    @Volatile private var intentProtocol: String? = null

    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        val container = (context.applicationContext as OrcaHandyApplication).container
        Thread({
            try {
                intentProtocol = intent.getStringExtra("protocol")
                when (intent.getStringExtra("mode")) {
                    "cloud" -> runCloud(container)
                    // #13: does this firmware report `mapping` (and the plate)? Field names and the mapping only.
                    "reporthints" -> container.repository.snapshot().printers.keys.forEach { id ->
                        val (fields, hints) = container.cloudReportHints(id.value) ?: run { Log.i(TAG, "report hints: no report yet"); return@forEach }
                        Log.i(TAG, "report hints: ${fields.size} fields; mapping ${"mapping" in fields}, ams_mapping ${"ams_mapping" in fields}, " +
                            "plate_idx ${"plate_idx" in fields}, gcode_file ${"gcode_file" in fields}, subtask_name ${"subtask_name" in fields}; " +
                            "hints: mapping ${hints?.mapping?.joinToString { "%04X".format(it) }}, plate ${hints?.plateIndex}, named ${hints?.subtaskName != null}")
                        Log.i(TAG, "report fields: ${fields.joinToString()}")
                    }
                    // Issue #16: the "Spool running low" notification with sample spools, to see how it reads
                    // (one spool, then two). Nothing is changed in the estimates.
                    // #12: a picture of a spool's label (files/<file>, default label.png) through the label scanner's
                    // text recognition and SpoolLabel: what it read and guessed.
                    "label" -> {
                        val file = File(context.filesDir, intent.getStringExtra("file") ?: "label.png")
                        val bitmap = android.graphics.BitmapFactory.decodeFile(file.path)
                            ?: run { Log.i(TAG, "label: no picture at files/${file.name}"); return@Thread }
                        val started = System.currentTimeMillis()
                        val recognizer = com.google.mlkit.vision.text.TextRecognition.getClient(
                            com.google.mlkit.vision.text.latin.TextRecognizerOptions.DEFAULT_OPTIONS,
                        )
                        val text = com.google.android.gms.tasks.Tasks.await(
                            recognizer.process(com.google.mlkit.vision.common.InputImage.fromBitmap(bitmap, 0)),
                            30, java.util.concurrent.TimeUnit.SECONDS,
                        ).text
                        recognizer.close()
                        Log.i(TAG, "label read in ${System.currentTimeMillis() - started} ms: ${text.replace('\n', '|')}")
                        Log.i(TAG, "label guess: ${dev.skye.orcahandy.core.stats.SpoolLabel.read(text)}")
                    }
                    "spoolwarning" -> {
                        val printer = container.repository.snapshot().printers.values.firstOrNull()
                        val id = printer?.id?.value ?: "demo"
                        val name = printer?.name?.trim() ?: "Workshop P2S"
                        dev.skye.orcahandy.app.filament.SpoolWarnings.post(
                            context, id, name,
                            listOf(dev.skye.orcahandy.app.filament.SpoolStore.LowSpool("A2", "PLA Basic", 86)),
                            quiet = false,
                        )
                        Thread.sleep(4_000)
                        dev.skye.orcahandy.app.filament.SpoolWarnings.post(
                            context, id + "-2", name,
                            listOf(
                                dev.skye.orcahandy.app.filament.SpoolStore.LowSpool("A2", "PLA Basic", 86),
                                dev.skye.orcahandy.app.filament.SpoolStore.LowSpool("Ext", "PETG HF", 41),
                            ),
                            quiet = false,
                        )
                        Log.i(TAG, "spoolwarning: posted")
                    }
                    // Issue #27: draws the home screen widget's real layout with sample contents into
                    // files/widget-printing.png and files/widget-idle.png (pull them with run-as).
                    "widgetcard" -> {
                        val done = java.util.concurrent.CountDownLatch(1)
                        android.os.Handler(android.os.Looper.getMainLooper()).post {
                            try {
                                listOf(
                                    "printing" to WidgetContent("3DBenchy_PLA_0.2mm", "Workshop P2S", 42, "1 h 20 min left\nDone 14:05", "p"),
                                    "idle" to WidgetContent("Workshop P2S", "Ready", null, null, "p"),
                                ).forEach { (name, content) ->
                                    val parent = android.widget.FrameLayout(context)
                                    val view = PrinterWidget.views(context, content).apply(context, parent)
                                    val w = (300 * context.resources.displayMetrics.density).toInt()
                                    val h = (140 * context.resources.displayMetrics.density).toInt()
                                    view.measure(android.view.View.MeasureSpec.makeMeasureSpec(w, android.view.View.MeasureSpec.EXACTLY), android.view.View.MeasureSpec.makeMeasureSpec(h, android.view.View.MeasureSpec.EXACTLY))
                                    view.layout(0, 0, w, h)
                                    val bitmap = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
                                    view.draw(android.graphics.Canvas(bitmap))
                                    File(context.filesDir, "widget-$name.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                                }
                                Log.i(TAG, "widgetcard: drawn")
                            } catch (e: Exception) {
                                Log.e(TAG, "widgetcard: ${e.javaClass.simpleName}: ${e.message}")
                            } finally {
                                done.countDown()
                            }
                        }
                        done.await(10, java.util.concurrent.TimeUnit.SECONDS)
                    }
                    // Issue #28: draws a sample progress card into files/share-test.jpg (pull it with run-as), with a
                    // made-up picture, so the card can be looked at without a print running.
                    "sharecard" -> {
                        val picture = android.graphics.Bitmap.createBitmap(1920, 1080, android.graphics.Bitmap.Config.ARGB_8888).apply {
                            val c = android.graphics.Canvas(this)
                            c.drawColor(android.graphics.Color.rgb(58, 66, 74))
                            val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.rgb(230, 120, 40) }
                            c.drawRoundRect(760f, 380f, 1160f, 780f, 40f, 40f, p)
                        }
                        val job = dev.skye.orcahandy.app.ui.JobUi("3DBenchy_PLA_0.2mm_plate_1", 0.42f, "42%", "1 h 20 min left", "Done 14:05", "Layer 101 of 240")
                        val withPicture = intent.getBooleanExtra("picture", true)
                        val card = dev.skye.orcahandy.app.ui.ProgressShare.render("Workshop P2S", "Printing", job, picture.takeIf { withPicture }, android.graphics.Color.rgb(61, 220, 132))
                        File(context.filesDir, "share-test.jpg").outputStream().use { card.compress(android.graphics.Bitmap.CompressFormat.JPEG, 92, it) }
                        Log.i(TAG, "sharecard: ${card.width}x${card.height} in files/share-test.jpg")
                    }
                    "pool" -> runPool(container)
                    "shared" -> runShared(container)
                    "teardown" -> runTeardown(container)
                    "remote" -> {
                        // --ei resend 200: the offer goes again every 200 ms, as when slow relays bring it back before the answer.
                        dev.skye.orcahandy.app.ui.RemoteCamSession.resendEveryMs = intent.getIntExtra("resend", 4_000).toLong()
                        try { runRemote(context, container) } finally { dev.skye.orcahandy.app.ui.RemoteCamSession.resendEveryMs = 4_000L }
                    }
                    "remotetimelapses" -> runRemoteTimelapses(context, container, intent.getStringExtra("job"))
                    "cloudfiles" -> runCloudFiles(container, intent.getBooleanExtra("download", true))
                    // --es mode keepalive --es action hold|release: the camera keep-awake alone, to check Android's freezer.
                    "keepalive" -> if (intent.getStringExtra("action") == "release") {
                        CameraKeepAlive.release(context.applicationContext, "debug test")
                        Log.i(TAG, "keepalive: released")
                    } else {
                        CameraKeepAlive.hold(context.applicationContext, "debug test")
                        Log.i(TAG, "keepalive: held (running=${CameraKeepAlive.running})")
                    }
                    // Experiments on Bambu's refusals: stop the camera at once, start the plugin again,
                    // or ask for the camera's address only (the printer sees no viewer).
                    "cloudstop" -> container.cloud.debugStopCameraNow().also { Log.i(TAG, "cloudstop: asked") }
                    "restartplugin" -> container.cloud.debugRestartPlugin().also { Log.i(TAG, "restartplugin: asked") }
                    "check" -> {
                        val serial = container.cloud.debugFirstSerial() ?: return@Thread Log.e(TAG, "check: no account printer").let { }
                        val answer = java.util.concurrent.LinkedBlockingQueue<String>()
                        container.cloud.debugCheckCamera(serial) { answer.put(it) }
                        Log.i(TAG, "check: ${answer.poll(40, java.util.concurrent.TimeUnit.SECONDS) ?: "no answer in 40 s"}")
                    }
                    "report" -> {
                        val serial = container.cloud.debugFirstSerial() ?: return@Thread Log.e(TAG, "report: no account printer").let { }
                        val answer = java.util.concurrent.LinkedBlockingQueue<String>()
                        if (intent.getBooleanExtra("camera", false)) container.cloud.debugPrinterReady(serial) { answer.put(it) }
                        else container.cloud.debugReportWait(serial) { answer.put(it) }
                        Log.i(TAG, "report: ${answer.poll(50, java.util.concurrent.TimeUnit.SECONDS) ?: "no answer in 50 s"}")
                    }
                    "turn" -> {
                        // Hands a TURN relay to the first OrcaHandy Cam, without saving it here; no url clears it.
                        val cam = container.cameraStore.config.value.cameras.firstOrNull { it.isOrcaHandyCam }
                        val url = intent.getStringExtra("url").orEmpty()
                        val relay = if (url.isEmpty()) null else dev.skye.orcahandy.core.camera.TurnRelay(url, intent.getStringExtra("user").orEmpty(), intent.getStringExtra("password").orEmpty())
                        Log.i(TAG, "turn: ${if (cam == null) "no Cam" else if (dev.skye.orcahandy.app.ui.handTurnRelay(cam, relay)) "handed (${if (relay == null) "cleared" else "set"})" else "not handed"}")
                    }
                    // The weekly summary now, as Monday's alarm sends it.
                    "weekly" -> context.sendBroadcast(android.content.Intent(context, dev.skye.orcahandy.app.WeeklySummaryReceiver::class.java))
                        .also { Log.i(TAG, "weekly: asked") }
                    "status" -> container.cloud.account.value.let { a ->
                        Log.i(TAG, "account: ${a.phase} step=${a.step} problem=${a.problem} printers=${a.printerCount} plugin=${a.pluginVersion}")
                    }
                    else -> run(context, container)
                }
            } catch (error: Throwable) {
                Log.e(TAG, "FAILED: ${error.javaClass.simpleName}: ${error.message}")
            } finally {
                pending.finish()
            }
        }, "orca-media-test").start()
    }

    private fun run(context: Context, container: AppContainer) {
        val config = container.lanPrinters.value.firstOrNull() ?: return Log.e(TAG, "FAILED: no printer added by IP address").let { }
        val dir = File(context.cacheDir, "media-test").apply { deleteRecursively(); mkdirs() }
        try {
            // Timelapse: three separate connections, one picture each.
            val frames = (1..3).mapNotNull { n ->
                val started = System.currentTimeMillis()
                val jpeg = FrameGrabber.grabJpeg(config)
                Log.i(TAG, "picture $n: ${jpeg?.size ?: 0} bytes in ${System.currentTimeMillis() - started} ms")
                jpeg?.let { File(dir, "frame_%05d.jpg".format(n)).apply { writeBytes(it) } }
            }
            val timelapse = File(dir, "timelapse.mp4")
            val encoded = TimelapseEncoder.encode(frames, timelapse, framesPerSecond = 2)
            Log.i(TAG, "timelapse: encoded=$encoded ${describe(timelapse)}")

            // Clip: four seconds of the live stream, as it arrives.
            val clipFile = File(dir, "clip.mp4")
            val recorder = ClipRecorder(clipFile)
            val client = RtspCameraClient.forPrinter(config, object : CameraListener {
                override fun onFormat(format: VideoFormat) = recorder.onFormat(format)
                override fun onAccessUnit(unit: AccessUnit) = recorder.onAccessUnit(unit)
                override fun onError(error: CameraException) {
                    Log.w(TAG, "clip stream: ${error.message}")
                }
            })
            client.start()
            Thread.sleep(4_000)
            client.close()
            Log.i(TAG, "clip: hasPictures=${recorder.finish()} ${describe(clipFile)}")
            Log.i(TAG, "DONE")
        } finally {
            dir.deleteRecursively()
        }
    }

    /**
     * `--es mode pool`: the camera pool on the first printer added by IP address, with no screen.
     * Opens a connection ahead of time, then three viewers in turn take it, play it until the
     * first keyframe and give it back; each round logs whether it was reused and how long the
     * format and the first keyframe took. The camera log (tag OrcaCamera) has every step.
     */
    private fun runPool(container: AppContainer) {
        val config = container.lanPrinters.value.firstOrNull() ?: return Log.e(TAG, "FAILED: no printer added by IP address").let { }
        val source = dev.skye.orcahandy.app.ui.CameraSource.Local(config)
        val pool = dev.skye.orcahandy.app.ui.CameraPool
        val newClient = { listener: CameraListener -> RtspCameraClient.forPrinter(config, listener) }
        pool.setTesting(true)
        try {
            val began = android.os.SystemClock.uptimeMillis()
            pool.prewarm(source, newClient)
            Log.i(TAG, "connecting ahead of time; waiting 3 s")
            Thread.sleep(3_000)
            for (round in 1..5) {
                val start = android.os.SystemClock.uptimeMillis()
                val formatAt = java.util.concurrent.atomic.AtomicLong(0)
                val keyAt = java.util.concurrent.atomic.AtomicLong(0)
                val pictures = java.util.concurrent.atomic.AtomicInteger(0)
                val done = java.util.concurrent.CountDownLatch(1)
                val listener = object : CameraListener {
                    override fun onFormat(format: VideoFormat) {
                        formatAt.compareAndSet(0, android.os.SystemClock.uptimeMillis() - start)
                    }

                    override fun onAccessUnit(unit: AccessUnit) {
                        pictures.incrementAndGet()
                        if (unit.isKeyFrame && keyAt.compareAndSet(0, android.os.SystemClock.uptimeMillis() - start)) done.countDown()
                    }

                    override fun onError(error: CameraException) {
                        Log.w(TAG, "round $round: ${error.message}")
                        done.countDown()
                    }

                    override fun onLog(line: String) {
                        Log.i("OrcaCamera", "[pool test, viewer $round] $line")
                    }
                }
                val lease = pool.lease(source, listener, newClient)
                lease.begin()
                done.await(8, java.util.concurrent.TimeUnit.SECONDS)
                Log.i(
                    TAG,
                    "round $round: format after ${formatAt.get()} ms, " +
                        "first keyframe after ${keyAt.get()} ms (${pictures.get()} pictures before it, counting it)",
                )
                Thread.sleep(1_000)
                lease.release(reusable = keyAt.get() != 0L)
                // Not a whole number of seconds: the printer's keyframes come every second exactly.
                Thread.sleep(1_500L + round * 330L)
            }
            Log.i(TAG, "DONE in ${android.os.SystemClock.uptimeMillis() - began} ms")
        } finally {
            pool.setTesting(false)
        }
    }

    /**
     * `--es mode teardown`: does closing one connection to the printer stop the video on another?
     * Connection A streams; B connects, gets a picture and closes, once with a TEARDOWN and once by
     * dropping the connection. Logs A's pictures per half second around each close.
     */
    private fun runTeardown(container: AppContainer) {
        val config = container.lanPrinters.value.firstOrNull() ?: return Log.e(TAG, "FAILED: no printer added by IP address").let { }
        for (teardown in listOf(true, false)) {
            val variant = if (teardown) "B closes with TEARDOWN" else "B drops its connection"
            val times = java.util.concurrent.ConcurrentLinkedQueue<Long>()
            val a = RtspCameraClient.forPrinter(config, object : CameraListener {
                override fun onAccessUnit(unit: AccessUnit) {
                    times += android.os.SystemClock.uptimeMillis()
                }

                override fun onError(error: CameraException) {
                    Log.w(TAG, "$variant: A failed: ${error.message}")
                }

                override fun onLog(line: String) {
                    Log.i("OrcaCamera", "[teardown test A] $line")
                }
            })
            a.start()
            Thread.sleep(3_000)
            val bKey = java.util.concurrent.CountDownLatch(1)
            val b = RtspCameraClient.forPrinter(
                config,
                object : CameraListener {
                    override fun onAccessUnit(unit: AccessUnit) {
                        if (unit.isKeyFrame) bKey.countDown()
                    }

                    override fun onLog(line: String) {
                        Log.i("OrcaCamera", "[teardown test B] $line")
                    }
                },
                RtspCameraClient.Settings(sendTeardown = teardown),
            )
            b.start()
            bKey.await(6, java.util.concurrent.TimeUnit.SECONDS)
            Thread.sleep(1_000)
            val closedAt = android.os.SystemClock.uptimeMillis()
            b.close()
            // A's video stops (the printer's bug): A revives it by itself (PAUSE and PLAY after 1.2 s of nothing).
            Thread.sleep(4_000)
            val buckets = (-4 until 8).map { half ->
                val from = closedAt + half * 500L
                times.count { it >= from && it < from + 500 }
            }
            Log.i(TAG, "$variant: A's pictures per half second, from 2 s before B closed to 4 s after (A revives by itself): $buckets")
            a.close()
            Thread.sleep(1_500)
        }
        Log.i(TAG, "DONE")
    }

    /**
     * `--es mode shared`: a viewer streams through the pool while three pictures are grabbed (the
     * timelapse's way) and a second viewer joins and leaves. The first viewer must never stop:
     * everything shares one connection. Logs its pictures per half second and each grab's time.
     */
    private fun runShared(container: AppContainer) {
        val config = container.lanPrinters.value.firstOrNull() ?: return Log.e(TAG, "FAILED: no printer added by IP address").let { }
        val source = dev.skye.orcahandy.app.ui.CameraSource.Local(config)
        val pool = dev.skye.orcahandy.app.ui.CameraPool
        val newClient = { listener: CameraListener -> RtspCameraClient.forPrinter(config, listener) }
        pool.setTesting(true)
        try {
            val times = java.util.concurrent.ConcurrentLinkedQueue<Long>()
            val start = android.os.SystemClock.uptimeMillis()
            val viewer = pool.lease(source, object : CameraListener {
                override fun onAccessUnit(unit: AccessUnit) {
                    times += android.os.SystemClock.uptimeMillis()
                }

                override fun onError(error: CameraException) {
                    Log.w(TAG, "viewer 1 failed: ${error.message}")
                }
            }, newClient)
            viewer.begin()
            Thread.sleep(3_000)
            repeat(3) { n ->
                val began = android.os.SystemClock.uptimeMillis()
                val jpeg = dev.skye.orcahandy.app.media.FrameGrabber.grabShared(source)
                Log.i(TAG, "grab ${n + 1}: ${jpeg?.size ?: 0} bytes in ${android.os.SystemClock.uptimeMillis() - began} ms")
                Thread.sleep(700)
            }
            val joinedAt = android.os.SystemClock.uptimeMillis()
            val firstKey = java.util.concurrent.atomic.AtomicLong(0)
            val second = pool.lease(source, object : CameraListener {
                override fun onAccessUnit(unit: AccessUnit) {
                    if (unit.isKeyFrame) firstKey.compareAndSet(0, android.os.SystemClock.uptimeMillis() - joinedAt)
                }
            }, newClient)
            second.begin()
            Thread.sleep(1_500)
            Log.i(TAG, "viewer 2 joined: its first keyframe after ${firstKey.get()} ms")
            second.release(reusable = true)
            Thread.sleep(2_000)
            val end = android.os.SystemClock.uptimeMillis()
            val buckets = ((start + 1_000) until end step 500).map { from -> times.count { it >= from && it < from + 500 } }
            Log.i(TAG, "viewer 1's pictures per half second, from 1 s in to the end: $buckets")
            viewer.release(reusable = true)
            Log.i(TAG, "DONE")
        } finally {
            pool.setTesting(false)
        }
    }

    private fun runCloud(container: AppContainer) {
        val cloud = container.cloud
        val printer = cloud.printers().firstOrNull() ?: return Log.e(TAG, "FAILED: no printer on the Bambu account (signed in?)").let { }
        // A test asks Bambu every time, as a tap on Try again does.
        cloud.forgetCameraRefusal()
        Log.i(TAG, "cloud camera opt-in (under Bambu Studio's name): ${cloud.cameraAsBambuStudio}")
        cloud.cameraUnavailableReason(printer.serial)?.let { Log.i(TAG, "cloud camera says: $it") }
        val started = System.currentTimeMillis()
        val firstSample = java.util.concurrent.atomic.AtomicLong(0)
        val samples = java.util.concurrent.atomic.AtomicInteger(0)
        val keyFrames = java.util.concurrent.atomic.AtomicInteger(0)
        val bytes = java.util.concurrent.atomic.AtomicLong(0)
        val formats = java.util.concurrent.atomic.AtomicInteger(0)
        val feed = dev.skye.orcahandy.core.cloud.CloudCameraFeed(object : CameraListener {
            override fun onFormat(format: VideoFormat) {
                formats.incrementAndGet()
                Log.i(TAG, "cloud camera format: ${format.width}x${format.height} fps=${format.frameRate}")
            }
        })
        // A printer also added by IP address: its firmware is known from the local network.
        val lanTwin = container.lanPrinters.value.firstOrNull { it.serial.equals(printer.serial, ignoreCase = true) }
        val firmwareHint = lanTwin?.let { container.repository.snapshot().printers[dev.skye.orcahandy.core.PrinterId(it.id)]?.firmware }
        Log.i(TAG, "firmware hint: ${firmwareHint ?: "none"}")
        val protocol = intentProtocol ?: "tutk"
        val session = cloud.openCamera(printer.serial, firmwareHint = firmwareHint, protocol = protocol, sink = object : dev.skye.orcahandy.app.cloud.BambuCloud.CameraSink {
            override fun onStarted() {
                Log.i(TAG, "cloud camera started after ${System.currentTimeMillis() - started} ms")
            }

            override fun onSample(data: ByteArray, presentationTimeUs: Long, keyFrame: Boolean) {
                if (samples.getAndIncrement() == 0) firstSample.set(System.currentTimeMillis() - started)
                if (keyFrame) keyFrames.incrementAndGet()
                bytes.addAndGet(data.size.toLong())
                feed.onSample(data, presentationTimeUs, keyFrame)
            }

            override fun onStopped(message: String, retryable: Boolean, retryInMs: Long) {
                Log.i(TAG, "cloud camera stopped: $message${if (retryInMs > 0) " (asks again in $retryInMs ms)" else ""}")
            }
        })
        Thread.sleep(20_000)
        session.close()
        Log.i(TAG, "cloud camera: first sample after ${firstSample.get()} ms, ${samples.get()} samples, " +
            "${keyFrames.get()} keyframes, ${bytes.get() / 1024} KB, ${formats.get()} formats")
        Log.i(TAG, "DONE")
    }

    private fun describe(file: File): String {
        if (!file.isFile) return "(no file)"
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.path)
            val ms = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
            val w = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
            val h = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
            val frames = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)
            "${file.length()} bytes, ${w}x$h, $ms ms, $frames frames"
        } catch (error: Exception) {
            "${file.length()} bytes, unreadable (${error.javaClass.simpleName})"
        } finally {
            retriever.release()
        }
    }

    private companion object {
        const val TAG = "OrcaMediaTest"
    }

    /** `--es mode remote`: the first OrcaHandy Cam through the internet, whatever the network. */
    private fun runCloudFiles(container: AppContainer, download: Boolean) {
        val serial = container.cloud.debugFirstSerial() ?: return Log.e(TAG, "FAILED: no printer on the Bambu account").let { }
        val began = android.os.SystemClock.uptimeMillis()
        fun ms() = android.os.SystemClock.uptimeMillis() - began
        val done = runCatching {
            container.cloud.withPrinterFiles(serial) { channel ->
                Log.i(TAG, "cloudfiles: tunnel open after ${ms()} ms")
                val files = channel.listTimelapses()
                Log.i(TAG, "cloudfiles: ${files.size} timelapse(s) after ${ms()} ms: ${files.take(4).joinToString { "${it.name} ${it.sizeBytes}" }}")
                val newest = files.firstOrNull()
                if (download && newest != null) {
                    val started = ms()
                    var got = 0L
                    val bytes = channel.download(newest.path, { got += it.size })
                    val took = ms() - started
                    Log.i(TAG, "cloudfiles: ${newest.name}: $bytes of ${newest.sizeBytes} bytes in $took ms (${if (took > 0) bytes * 1000 / took / 1024 else 0} KB/s), checked")
                }
                true
            }
        }.onFailure { Log.e(TAG, "cloudfiles: FAILED after ${ms()} ms: ${it.javaClass.simpleName}: ${it.message}") }.getOrNull()
        Log.i(TAG, if (done == true) "cloudfiles: done after ${ms()} ms" else "cloudfiles: FAILED, the tunnel didn't open (see OrcaCloud)")
    }

    private fun runRemoteTimelapses(context: Context, container: AppContainer, wanted: String?) {
        val cam = container.cameraStore.config.value.cameras.firstOrNull { it.isOrcaHandyCam }
            ?: return Log.e(TAG, "FAILED: no OrcaHandy Cam added").let { }
        dev.skye.orcahandy.app.ui.RemoteCams.appContext = context.applicationContext
        val began = android.os.SystemClock.uptimeMillis()
        fun ms() = android.os.SystemClock.uptimeMillis() - began
        val done = dev.skye.orcahandy.app.ui.RemoteCams.withTimelapses(cam) { get ->
            Log.i(TAG, "remotetimelapses: link up after ${ms()} ms")
            val status = get("/timelapse/status").use { String(it.body.readBytes(), Charsets.UTF_8) }
            val jobs = dev.skye.orcahandy.app.media.camStatusJobs(status)
            Log.i(TAG, "remotetimelapses: list after ${ms()} ms, ${status.length} chars, ${jobs.size} job(s): ${jobs.joinToString { it.id + " " + it.state }}")
            val job = jobs.firstOrNull { it.id == wanted } ?: jobs.firstOrNull { wanted == null && it.state == "ready" }
                ?: return@withTimelapses Log.i(TAG, "remotetimelapses: no ready job to read").let { true }
            val videos = dev.skye.orcahandy.app.media.camStatusVideos(status, job.id)
            for (video in videos) {
                val lens = video.lens?.let { "&lens=" + java.net.URLEncoder.encode(it, "UTF-8") }.orEmpty()
                val digest = java.security.MessageDigest.getInstance("SHA-256")
                val started = ms()
                var bytes = 0L
                get("/timelapse/video?job=${job.id}$lens").use { response ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val n = response.body.read(buffer)
                        if (n < 0) break
                        digest.update(buffer, 0, n)
                        bytes += n
                    }
                }
                val took = ms() - started
                val sha = digest.digest().joinToString("") { "%02x".format(it) }.take(16)
                Log.i(TAG, "remotetimelapses: ${video.lens ?: "main"}: $bytes of ${video.bytes} bytes in $took ms" +
                    " (${if (took > 0) bytes * 1000 / took / 1024 else 0} KB/s), sha256 $sha…, ${if (bytes == video.bytes) "WHOLE" else "INCOMPLETE"}")
            }
            true
        }
        Log.i(TAG, if (done == true) "remotetimelapses: done after ${ms()} ms" else "remotetimelapses: FAILED, the Cam wasn't reached through its link")
    }

    private fun runRemote(context: Context, container: AppContainer) {
        val cam = container.cameraStore.config.value.cameras.firstOrNull { it.isOrcaHandyCam }
            ?: return Log.e(TAG, "FAILED: no OrcaHandy Cam added").let { }
        dev.skye.orcahandy.app.ui.RemoteCams.appContext = context.applicationContext
        val began = android.os.SystemClock.uptimeMillis()
        val frames = java.util.concurrent.atomic.AtomicInteger()
        var firstFrameAt = 0L
        val session = dev.skye.orcahandy.app.ui.RemoteCamSession(context, cam)
        session.start()
        var lastState: Any? = null
        var sinkAdded = false
        try {
            while (android.os.SystemClock.uptimeMillis() - began < 30_000) {
                val state = session.state.value
                if (state != lastState) {
                    Log.i(TAG, "remote: ${state.name.lowercase()} after ${android.os.SystemClock.uptimeMillis() - began} ms (pairing code kept: ${cam.pairing.isNotEmpty()})")
                    lastState = state
                }
                if (state == dev.skye.orcahandy.app.ui.RemoteCamSession.State.FAILED) break
                val track = session.track.value
                if (track != null && !sinkAdded) {
                    sinkAdded = true
                    var windowStart = android.os.SystemClock.uptimeMillis()
                    var windowFrames = 0
                    track.addSink { frame ->
                        if (frames.incrementAndGet() == 1) {
                            firstFrameAt = android.os.SystemClock.uptimeMillis() - began
                            Log.i(TAG, "remote: first picture after $firstFrameAt ms, ${frame.buffer.width}x${frame.buffer.height}")
                        }
                        windowFrames++
                        val now = android.os.SystemClock.uptimeMillis()
                        if (now - windowStart >= 5_000) {
                            Log.i(TAG, "remote: last 5 s: ${windowFrames * 1000 / (now - windowStart)} pictures/s, now ${frame.buffer.width}x${frame.buffer.height}")
                            windowStart = now
                            windowFrames = 0
                        }
                    }
                }
                Thread.sleep(200)
            }
            if (session.state.value == dev.skye.orcahandy.app.ui.RemoteCamSession.State.CONNECTED) {
                val status = kotlinx.coroutines.runBlocking { session.status() }
                Log.i(TAG, "remote: controls answer: ${if (status != null) "yes (streaming=${status.streaming}, viewers=${status.viewers})" else "no"}")
            }
        } finally {
            session.close()
        }
        Log.i(TAG, "remote DONE: ${frames.get()} pictures in 30 s${if (firstFrameAt > 0) ", the first after $firstFrameAt ms" else ""}")
    }
}
