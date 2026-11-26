package com.example.chatemergencia

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Base64
import android.util.Log
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.ScrollView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.AdvertisingOptions
import com.google.android.gms.nearby.connection.ConnectionInfo
import com.google.android.gms.nearby.connection.ConnectionLifecycleCallback
import com.google.android.gms.nearby.connection.ConnectionResolution
import com.google.android.gms.nearby.connection.ConnectionsClient
import com.google.android.gms.nearby.connection.ConnectionsStatusCodes
import com.google.android.gms.nearby.connection.DiscoveredEndpointInfo
import com.google.android.gms.nearby.connection.DiscoveryOptions
import com.google.android.gms.nearby.connection.EndpointDiscoveryCallback
import com.google.android.gms.nearby.connection.Payload
import com.google.android.gms.nearby.connection.PayloadCallback
import com.google.android.gms.nearby.connection.PayloadTransferUpdate
import com.google.android.gms.nearby.connection.Strategy
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

// ---------------------------------------------------------------------------
//  Modelo de mensaje
// ---------------------------------------------------------------------------
data class ChatMessage(
    val id: String,          // id único del mensaje: evita duplicados en la malla
    val uid: String,         // id fijo del dispositivo que lo escribió
    val sender: String,
    val text: String,
    val ts: Long,
    val ttl: Int,            // saltos restantes (multi-hop)
    val sos: Boolean,
    val mine: Boolean = false,
    val system: Boolean = false,
    val photoChunks: Int = 0   // >0 = mensaje con foto dividida en N trozos
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("k", "m")
        put("i", id); put("u", uid); put("s", sender); put("t", text)
        put("ts", ts); put("ttl", ttl); put("sos", sos); put("pc", photoChunks)
    }

    fun toBytes(): ByteArray = toJson().toString().toByteArray(Charsets.UTF_8)

    companion object {
        fun fromJson(o: JSONObject) = ChatMessage(
            o.getString("i"), o.getString("u"), o.getString("s"), o.getString("t"),
            o.getLong("ts"), o.getInt("ttl"), o.optBoolean("sos", false),
            photoChunks = o.optInt("pc", 0)
        )
    }
}

// ---------------------------------------------------------------------------
//  Adapter: burbujas de chat (mías a la derecha, de otros a la izquierda)
// ---------------------------------------------------------------------------
class MsgAdapter(
    private val items: List<ChatMessage>,
    private val onClick: (ChatMessage) -> Unit,
    private val loadPhoto: (ChatMessage) -> Bitmap?
) : RecyclerView.Adapter<MsgAdapter.VH>() {

    class VH(
        val row: FrameLayout, val bubble: LinearLayout,
        val name: TextView, val image: ImageView, val body: TextView, val time: TextView
    ) : RecyclerView.ViewHolder(row)

    private val fmt = SimpleDateFormat("h:mm a", Locale.getDefault())   // 12 horas

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val ctx = parent.context
        val d = ctx.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()

        val row = FrameLayout(ctx).apply {
            layoutParams = RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
            setPadding(dp(8), dp(3), dp(8), dp(3))
        }
        val bubble = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(6))
        }
        val name = TextView(ctx).apply {
            textSize = 12f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(0xFF37474F.toInt())
        }
        val body = TextView(ctx).apply {
            textSize = 16f
            setTextColor(0xFF000000.toInt())
        }
        val time = TextView(ctx).apply {
            textSize = 11f
            setTextColor(0xFF616161.toInt())
        }
        val image = ImageView(ctx).apply {
            adjustViewBounds = true
            maxHeight = dp(260)
            scaleType = ImageView.ScaleType.FIT_START
            visibility = View.GONE
        }
        bubble.addView(name)
        bubble.addView(image, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(2); bottomMargin = dp(4) })
        bubble.addView(body)
        bubble.addView(time, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { gravity = Gravity.END; topMargin = dp(2) })
        // Ancho completo menos márgenes: el texto siempre tiene espacio para leerse
        row.addView(bubble, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        return VH(row, bubble, name, image, body, time)
    }

    override fun onBindViewHolder(h: VH, position: Int) {
        val m = items[position]
        val d = h.row.resources.displayMetrics.density
        val lp = h.bubble.layoutParams as FrameLayout.LayoutParams
        fun dp(v: Int) = (v * d).toInt()

        if (m.system) {
            lp.leftMargin = dp(24); lp.rightMargin = dp(24)
            h.body.gravity = Gravity.CENTER_HORIZONTAL
            h.bubble.background = null
            h.bubble.setOnClickListener(null)
            h.bubble.isClickable = false
            h.name.visibility = View.GONE
            h.time.visibility = View.GONE
            h.image.visibility = View.GONE
            h.body.visibility = View.VISIBLE
            h.body.text = m.text
            h.body.textSize = 13f
            h.body.setTextColor(0xFF9E9E9E.toInt())
            h.body.setTypeface(null, Typeface.NORMAL)
        } else {
            // Mis mensajes se alejan del borde izquierdo; los ajenos del derecho
            lp.leftMargin = if (m.mine) dp(56) else 0
            lp.rightMargin = if (m.mine) 0 else dp(56)
            h.body.gravity = Gravity.START
            h.bubble.background = GradientDrawable().apply {
                cornerRadius = 14f * d
                setColor(
                    when {
                        m.sos -> 0xFFFFCDD2.toInt()
                        m.mine -> 0xFFBBDEFB.toInt()
                        else -> 0xFFEEEEEE.toInt()
                    }
                )
            }
            h.bubble.setOnClickListener { onClick(m) }
            if (m.mine) h.name.visibility = View.GONE
            else { h.name.visibility = View.VISIBLE; h.name.text = m.sender }
            val bmp = if (m.photoChunks > 0) loadPhoto(m) else null
            if (bmp != null) {
                h.image.setImageBitmap(bmp); h.image.visibility = View.VISIBLE
            } else {
                h.image.setImageDrawable(null); h.image.visibility = View.GONE
            }
            h.body.text = if (m.photoChunks > 0 && bmp == null) "Foto no disponible" else m.text
            h.body.visibility =
                if (m.photoChunks > 0 && bmp != null && m.text.isEmpty()) View.GONE else View.VISIBLE
            h.body.textSize = 16f
            h.body.setTextColor(0xFF000000.toInt())
            h.body.setTypeface(null, if (m.sos) Typeface.BOLD else Typeface.NORMAL)
            h.time.visibility = View.VISIBLE
            h.time.text = fmt.format(Date(m.ts))
        }
        h.bubble.layoutParams = lp
    }

    override fun getItemCount() = items.size
}

// ---------------------------------------------------------------------------
//  Actividad principal
// ---------------------------------------------------------------------------
class MainActivity : AppCompatActivity() {

    companion object {
        private const val SERVICE_ID = "com.example.emergenciachat.SERVICE"
        // P2P_CLUSTER = topología M-a-N: cada teléfono puede conectarse a varios (malla)
        private val STRATEGY = Strategy.P2P_CLUSTER
        private const val MAX_TTL = 20           // máximo de saltos por mensaje (cubre cadenas de 20)
        private const val MAX_PEERS = 4          // conexiones simultáneas por teléfono (límite práctico de Nearby)
        private const val RECONSIDER_MS = 20_000L // cada cuánto se revisan los dispositivos vistos sin conectar
        private const val MAX_SEEN = 2000        // memoria de ids ya vistos
        private const val MAX_STORED = 300       // mensajes guardados en el teléfono
        private const val PING_MS = 10_000L      // medición de latencia entre vecinos
        private const val SYNC_MS = 45_000L      // re-sincronización periódica
        private const val STORE_FILE = "messages.json"
        private const val DELIVERY_FILE = "delivery.json"
        private const val PHOTO_CHUNK = 18_000       // bytes de foto por trozo (Nearby limita BYTES a 32 KB)
        private const val PHOTO_MAX_SIDE = 640       // lado máximo de la foto enviada (px)
        private const val PHOTO_MAX_BYTES = 120_000  // tamaño objetivo tras comprimir
    }

    private lateinit var connections: ConnectionsClient
    private val handler = Handler(Looper.getMainLooper())

    private var myUid = ""                       // id fijo del dispositivo
    private val myId get() = myUid.take(8)       // parte corta usada en el nombre de red
    private var nickname = ""
    private var started = false

    // Estado de la malla (los callbacks de Nearby llegan en el hilo principal)
    private val connected = LinkedHashMap<String, String>()   // endpointId -> nombre
    private val endpointNames = HashMap<String, String>()
    private val pending = HashSet<String>()
    private val discovered = HashMap<String, String>()          // endpointId -> nombre (vistos en el radio)
    private val neighborsOf = HashMap<String, Set<String>>()    // endpointId -> ids cortos de SUS vecinos
    private val seen = LinkedHashSet<String>()

    private val messages = mutableListOf<ChatMessage>()       // ordenados por ts

    // A quién se ha enviado cada mensaje: idMensaje -> nombres de los destinatarios
    private val delivered = HashMap<String, LinkedHashSet<String>>()
    private val payloadToMsg = LinkedHashMap<Long, String>()  // idPayload -> idMensaje
    private var radioError = false

    // ---- Monitoreo / métricas ----
    private class PeerStat(var name: String) {
        var sent = 0; var recv = 0
        var last = -1L; var min = Long.MAX_VALUE; var max = 0L; var sum = 0L
    }
    private val peerStats = LinkedHashMap<String, PeerStat>()
    private val startMs = SystemClock.elapsedRealtime()
    private var lastTick = startMs
    private var timeWithPeers = 0L
    private var lostAt = 0L
    private val recoveries = mutableListOf<Long>()
    private var connectsCount = 0
    private var disconnectsCount = 0
    private var sentText = 0
    private var sentPhotos = 0
    private var recvText = 0
    private var recvPhotos = 0
    private var forwarded = 0
    private var duplicates = 0
    private var bytesSent = 0L
    private var bytesReceived = 0L
    private val hopHist = IntArray(MAX_TTL + 1)
    private val events = mutableListOf<String>()

    // Fotos en recepción (se muestran cuando llegan todos los trozos)
    private class PhotoAssembly {
        var meta: ChatMessage? = null
        val chunks = HashMap<Int, ByteArray>()
        val started = System.currentTimeMillis()
    }
    private val incoming = LinkedHashMap<String, PhotoAssembly>()
    private val photoSentAt = HashMap<String, Long>()
    private val photoCache = object : LruCache<String, Bitmap>(16 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    private val pickPhoto =
        registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            if (uri != null) processPhoto(uri)
        }
    private lateinit var adapter: MsgAdapter
    private lateinit var rv: RecyclerView
    private lateinit var tvStatus: TextView
    private lateinit var etMessage: EditText

    // --------------------------- ciclo de vida -----------------------------
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        // Respeta barra de estado, barra de navegación y teclado
        val root = findViewById<View>(R.id.root)
        val header = findViewById<View>(R.id.header)
        val headerPadTop = header.paddingTop
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            header.setPadding(header.paddingLeft, headerPadTop + bars.top, header.paddingRight, header.paddingBottom)
            v.setPadding(bars.left, 0, bars.right, maxOf(bars.bottom, ime.bottom))
            insets
        }
        ViewCompat.requestApplyInsets(root)

        val prefs = getSharedPreferences("chat", Context.MODE_PRIVATE)
        myUid = prefs.getString("uid", null) ?: UUID.randomUUID().toString().also {
            prefs.edit().putString("uid", it).apply()
        }

        connections = Nearby.getConnectionsClient(this)

        tvStatus = findViewById(R.id.tvStatus)
        etMessage = findViewById(R.id.etMessage)
        rv = findViewById(R.id.rvMessages)
        adapter = MsgAdapter(messages, { showDeliveryDialog(it) }, { loadPhotoBitmap(it) })
        rv.layoutManager = LinearLayoutManager(this).apply { stackFromEnd = true }
        rv.adapter = adapter

        loadMessages()
        loadDelivery()

        findViewById<View>(R.id.tvMonitor).setOnClickListener { showMonitor() }
        findViewById<Button>(R.id.btnPhoto).setOnClickListener { pickPhoto.launch("image/*") }
        findViewById<Button>(R.id.btnSend).setOnClickListener {
            val t = etMessage.text.toString().trim()
            if (t.isNotEmpty()) { sendMessage(t.take(500), false); etMessage.setText("") }
        }
        findViewById<Button>(R.id.btnHelp).setOnClickListener {
            sendMessage("¡NECESITO AYUDA! Estoy atrapado/a o en peligro.", true)
        }
        findViewById<Button>(R.id.btnInjured).setOnClickListener {
            sendMessage("HAY HERIDOS. Necesitamos asistencia médica.", true)
        }
        findViewById<Button>(R.id.btnSafe).setOnClickListener {
            sendMessage("Estoy bien, a salvo.", false)
        }

        askNicknameThenStart()
    }

    override fun onResume() {
        super.onResume()
        // Por si el usuario concedió el permiso desde Ajustes y volvió a la app
        if (!started && nickname.isNotEmpty() && missingPermissions().isEmpty()) startMesh()
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
        connections.stopAdvertising()
        connections.stopDiscovery()
        connections.stopAllEndpoints()
    }

    // --------------------------- nombre y permisos ------------------------
    private fun askNicknameThenStart() {
        val prefs = getSharedPreferences("chat", Context.MODE_PRIVATE)
        val saved = prefs.getString("nick", null)
        if (saved != null) { nickname = saved; requestPermissionsThenStart(); return }

        val input = EditText(this).apply { hint = "Tu nombre"; maxLines = 1 }
        AlertDialog.Builder(this)
            .setTitle("¿Cómo te llamas?")
            .setView(input)
            .setCancelable(false)
            .setPositiveButton("Entrar") { _, _ ->
                nickname = input.text.toString().trim().replace("|", "")
                    .ifEmpty { "Anónimo" }.take(15)
                prefs.edit().putString("nick", nickname).apply()
                requestPermissionsThenStart()
            }.show()
    }

    private fun requiredPermissions(): Array<String> {
        val p = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= 33) p += Manifest.permission.NEARBY_WIFI_DEVICES
        if (Build.VERSION.SDK_INT >= 31) {
            p += Manifest.permission.BLUETOOTH_SCAN
            p += Manifest.permission.BLUETOOTH_ADVERTISE
            p += Manifest.permission.BLUETOOTH_CONNECT
        }
        p += Manifest.permission.ACCESS_COARSE_LOCATION
        p += Manifest.permission.ACCESS_FINE_LOCATION
        return p.toTypedArray()
    }

    private fun hasPerm(p: String) =
        ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    /** Permisos realmente obligatorios (la ubicación precisa solo hace falta en Android 11 o menos). */
    private fun missingPermissions(): List<String> {
        val p = requiredPermissions().toMutableList()
        if (Build.VERSION.SDK_INT > 30) p.remove(Manifest.permission.ACCESS_FINE_LOCATION)
        return p.filter { !hasPerm(it) }
    }

    private val permLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            if (missingPermissions().isEmpty()) startMesh() else showPermissionDialog()
        }

    private fun requestPermissionsThenStart() {
        if (missingPermissions().isEmpty()) startMesh()
        else permLauncher.launch(requiredPermissions())
    }

    private fun showPermissionDialog() {
        tvStatus.text = "Faltan permisos"
        AlertDialog.Builder(this)
            .setTitle("Faltan permisos")
            .setMessage(
                "La app necesita el permiso de UBICACIÓN (aproximada o precisa) y los de " +
                        "dispositivos cercanos para encontrar otros teléfonos. No usa GPS ni internet.\n\n" +
                        "Entra a Ajustes → Permisos y activa Ubicación y Dispositivos cercanos."
            )
            .setCancelable(false)
            .setPositiveButton("Abrir ajustes") { _, _ ->
                startActivity(
                    Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", packageName, null)
                    )
                )
            }
            .setNegativeButton("Reintentar") { _, _ -> requestPermissionsThenStart() }
            .show()
    }

    // --------------------------- malla Nearby -------------------------------
    private fun localName() = "$nickname|$myId"
    private fun displayName(raw: String) = raw.substringBeforeLast('|')

    private fun startMesh() {
        if (started) return
        started = true
        updateStatus()
        startAdvertisingNow()
        startDiscoveryNow()
        handler.postDelayed(syncRunnable, SYNC_MS)
        handler.postDelayed(pingRunnable, PING_MS)
        handler.postDelayed(reconsiderRunnable, RECONSIDER_MS)
        logEvent("Red iniciada como $nickname")
    }

    private fun startAdvertisingNow(attempt: Int = 0) {
        connections.startAdvertising(
            localName(), SERVICE_ID, lifecycleCallback,
            AdvertisingOptions.Builder().setStrategy(STRATEGY).build()
        ).addOnSuccessListener {
            radioError = false; updateStatus()
        }.addOnFailureListener { e ->
            val code = (e as? ApiException)?.statusCode
            if (code == ConnectionsStatusCodes.STATUS_ALREADY_ADVERTISING) return@addOnFailureListener
            onRadioFailure("advertising", e, attempt) { startAdvertisingNow(it) }
        }
    }

    private fun startDiscoveryNow(attempt: Int = 0) {
        connections.startDiscovery(
            SERVICE_ID, discoveryCallback,
            DiscoveryOptions.Builder().setStrategy(STRATEGY).build()
        ).addOnSuccessListener {
            radioError = false; updateStatus()
        }.addOnFailureListener { e ->
            val code = (e as? ApiException)?.statusCode
            if (code == ConnectionsStatusCodes.STATUS_ALREADY_DISCOVERING) return@addOnFailureListener
            onRadioFailure("discovery", e, attempt) { startDiscoveryNow(it) }
        }
    }

    /** Los errores no se muestran en el chat: se reintenta y se registra en Logcat. */
    private fun onRadioFailure(tag: String, e: Exception, attempt: Int, retry: (Int) -> Unit) {
        Log.e("EmergenciaChat", "$tag: ${e.message}")
        if (attempt < 2 && e.message?.contains("MISSING_PERMISSION") != true) {
            handler.postDelayed({ retry(attempt + 1) }, 4000)
        } else {
            radioError = true
            updateStatus()
        }
    }

    private val discoveryCallback = object : EndpointDiscoveryCallback() {
        override fun onEndpointFound(id: String, info: DiscoveredEndpointInfo) {
            endpointNames[id] = info.endpointName
            discovered[id] = info.endpointName
            considerEndpoint(id)
        }

        override fun onEndpointLost(id: String) {
            discovered.remove(id)
        }
    }

    private fun shortIdOf(endpointId: String): String =
        (endpointNames[endpointId] ?: "").substringAfterLast('|')

    /**
     * Política para que la red funcione igual con 2 o con 20 teléfonos:
     *  - Nunca más de MAX_PEERS conexiones (evita saturar el radio).
     *  - Las primeras MAX_PEERS-1 ranuras se aceptan sin condiciones.
     *  - La última ranura se reserva para "puentes": solo se usa con dispositivos que
     *    NO están ya en mi vecindad de 2 saltos. Así los grupos cercanos no se cierran
     *    sobre sí mismos y la red sigue conectada.
     */
    private fun wantConnection(id: String): Boolean {
        if (connected.containsKey(id)) return false
        val others = (connected.keys + pending).filter { it != id }.toSet()
        if (others.size >= MAX_PEERS) return false
        if (others.size < MAX_PEERS - 1) return true
        val near = HashSet<String>()
        for (o in others) {
            near.add(shortIdOf(o))
            neighborsOf[o]?.let { near.addAll(it) }
        }
        return shortIdOf(id) !in near
    }

    private fun considerEndpoint(id: String) {
        // Desempate: inicia el de id menor; el otro lo intenta a los 4 s si no hubo conexión.
        if (myId < shortIdOf(id)) requestConn(id)
        else handler.postDelayed({ requestConn(id) }, 4000)
    }

    /** Revisa periódicamente los dispositivos vistos: si queda ranura (o aparece un puente), conecta. */
    private val reconsiderRunnable = object : Runnable {
        override fun run() {
            for (id in discovered.keys.toList()) {
                if (!connected.containsKey(id) && !pending.contains(id)) considerEndpoint(id)
            }
            handler.postDelayed(this, RECONSIDER_MS)
        }
    }

    /** Informa a los vecinos de quiénes son mis vecinos (sirve para elegir "puentes"). */
    private fun sendNeighbors(endpointIds: List<String>) {
        if (endpointIds.isEmpty()) return
        val arr = JSONArray()
        connected.keys.forEach { arr.put(shortIdOf(it)) }
        val o = JSONObject().put("k", "n").put("ids", arr)
        rawSend(endpointIds, Payload.fromBytes(o.toString().toByteArray(Charsets.UTF_8)))
    }

    private fun handleNeighbors(o: JSONObject, fromId: String) {
        val arr = o.optJSONArray("ids") ?: return
        val s = HashSet<String>()
        for (i in 0 until arr.length()) s.add(arr.getString(i))
        neighborsOf[fromId] = s
    }

    private fun requestConn(id: String, attempt: Int = 0) {
        if (connected.containsKey(id) || pending.contains(id)) return
        if (!wantConnection(id)) return
        pending.add(id)
        connections.requestConnection(localName(), id, lifecycleCallback)
            .addOnFailureListener {
                pending.remove(id)
                if (attempt < 3 && !connected.containsKey(id)) {
                    handler.postDelayed({ requestConn(id, attempt + 1) }, 3000L * (attempt + 1))
                }
            }
    }

    private val lifecycleCallback = object : ConnectionLifecycleCallback() {
        override fun onConnectionInitiated(id: String, info: ConnectionInfo) {
            endpointNames[id] = info.endpointName
            if (!pending.contains(id) && !wantConnection(id)) {
                // Sin ranuras libres (o no aporta conectividad nueva): se rechaza
                connections.rejectConnection(id)
                return
            }
            pending.add(id)
            // En una emergencia aceptamos automáticamente a cualquier usuario de la app.
            connections.acceptConnection(id, payloadCallback)
        }

        override fun onConnectionResult(id: String, result: ConnectionResolution) {
            pending.remove(id)
            if (result.status.isSuccess) {
                val name = displayName(endpointNames[id] ?: "?")
                accountAvailability()
                val wasEmpty = connected.isEmpty()
                connected[id] = name
                connectsCount++
                peerStats[id] = PeerStat(name)
                if (wasEmpty && lostAt != 0L) { recoveries.add(now() - lostAt); lostAt = 0L }
                logEvent("Conectado: $name")
                addSystem("Conectado con $name")
                updateStatus()
                sendHave(listOf(id))   // sincronizar historial con el nuevo vecino
                sendNeighbors(connected.keys.toList())
            }
        }

        override fun onDisconnected(id: String) {
            accountAvailability()
            val name = connected.remove(id)
            neighborsOf.remove(id)
            pending.remove(id)
            if (name != null) {
                disconnectsCount++
                logEvent("Desconectado: $name")
                if (connected.isEmpty()) lostAt = now()
                addSystem("Desconectado: $name")
            }
            sendNeighbors(connected.keys.toList())
            updateStatus()
        }
    }

    // --------------------------- recepción ----------------------------------
    private val payloadCallback = object : PayloadCallback() {
        override fun onPayloadReceived(fromId: String, payload: Payload) {
            if (payload.type != Payload.Type.BYTES) return
            val bytes = payload.asBytes() ?: return
            bytesReceived += bytes.size
            val o = try { JSONObject(String(bytes, Charsets.UTF_8)) } catch (e: Exception) { return }
            when (o.optString("k")) {
                "m" -> handleMessage(o, fromId)
                "h" -> handleHave(o, fromId)
                "c" -> handleChunk(o, fromId)
                "p" -> handlePing(o, fromId)
                "o" -> handlePong(o, fromId)
                "n" -> handleNeighbors(o, fromId)
            }
        }

        override fun onPayloadTransferUpdate(endpointId: String, update: PayloadTransferUpdate) {
            // Solo nos interesan los envíos propios que terminaron bien
            if (update.status != PayloadTransferUpdate.Status.SUCCESS) return
            val msgId = payloadToMsg[update.payloadId] ?: return
            val name = connected[endpointId] ?: displayName(endpointNames[endpointId] ?: return)
            if (delivered.getOrPut(msgId) { LinkedHashSet() }.add(name)) saveDelivery()
        }
    }

    /** Envía un mensaje registrando a quién se envía. */
    private fun sendTracked(endpointIds: List<String>, msg: ChatMessage) {
        if (endpointIds.isEmpty()) return
        val p = Payload.fromBytes(msg.toBytes())
        payloadToMsg[p.id] = msg.id
        if (payloadToMsg.size > 1000) payloadToMsg.remove(payloadToMsg.keys.first())
        rawSend(endpointIds, p)
    }

    private fun handleMessage(o: JSONObject, fromId: String) {
        val msg = try { ChatMessage.fromJson(o) } catch (e: Exception) { return }
        if (msg.photoChunks > 0) { handlePhotoMeta(msg, fromId); return }
        if (!markSeen(msg.id)) { duplicates++; return }   // ya lo teníamos -> ignorar

        recvText++
        recordHops(msg.ttl)
        insertMessage(msg.copy(mine = msg.uid == myUid))

        // Reenvío (flooding): extiende el alcance más allá de un salto.
        if (msg.ttl > 1) {
            val others = connected.keys.filter { it != fromId }
            if (others.isNotEmpty()) { forwarded++; sendTracked(others, msg.copy(ttl = msg.ttl - 1)) }
        }
    }

    /** El vecino nos dice qué ids tiene; le enviamos los que le faltan. */
    private fun handleHave(o: JSONObject, fromId: String) {
        val arr = o.optJSONArray("ids") ?: return
        val theirs = HashSet<String>()
        for (i in 0 until arr.length()) theirs.add(arr.getString(i))

        // Mis mensajes que ese vecino ya tiene cuentan como entregados a él
        val name = connected[fromId] ?: displayName(endpointNames[fromId] ?: "?")
        var changed = false
        messages.forEach {
            if (!it.system && it.mine && it.id in theirs &&
                delivered.getOrPut(it.id) { LinkedHashSet() }.add(name)) changed = true
        }
        if (changed) saveDelivery()

        messages.filter { !it.system && it.id !in theirs }
            .takeLast(MAX_STORED)
            .forEach { m ->
                if (m.photoChunks > 0) sendStoredPhoto(fromId, m)
                else sendTracked(listOf(fromId), m.copy(ttl = MAX_TTL))
            }
    }

    private fun sendHave(endpointIds: List<String>) {
        if (endpointIds.isEmpty()) return
        val arr = JSONArray()
        messages.filter { !it.system }.takeLast(MAX_STORED).forEach { arr.put(it.id) }
        val bytes = JSONObject().put("k", "h").put("ids", arr).toString().toByteArray(Charsets.UTF_8)
        rawSend(endpointIds, Payload.fromBytes(bytes))
    }

    private val syncRunnable = object : Runnable {
        override fun run() {
            sendHave(connected.keys.toList())
            sendNeighbors(connected.keys.toList())
            handler.postDelayed(this, SYNC_MS)
        }
    }

    // --------------------------- envío ---------------------------------------
    private fun sendMessage(text: String, sos: Boolean) {
        val msg = ChatMessage(
            id = UUID.randomUUID().toString(), uid = myUid,
            sender = nickname, text = text,
            ts = System.currentTimeMillis(), ttl = MAX_TTL, sos = sos, mine = true
        )
        markSeen(msg.id)
        insertMessage(msg)
        sentText++
        sendTracked(connected.keys.toList(), msg)   // si no hay nadie, se sincroniza al conectar
    }

    /** true si el id es nuevo; false si ya se había visto. */
    private fun markSeen(id: String): Boolean {
        if (!seen.add(id)) return false
        if (seen.size > MAX_SEEN) seen.remove(seen.first())
        return true
    }

    // --------------------------- monitoreo y métricas ---------------------------
    private fun now() = SystemClock.elapsedRealtime()

    private fun logEvent(text: String) {
        val t = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        events.add("$t  $text")
        if (events.size > 100) events.removeAt(0)
    }

    /** Acumula el tiempo con al menos un vecino (se llama ANTES de modificar `connected`). */
    private fun accountAvailability() {
        val n = now()
        if (connected.isNotEmpty()) timeWithPeers += n - lastTick
        lastTick = n
    }

    /** Todos los envíos pasan por aquí para contar el tráfico. */
    private fun rawSend(ids: List<String>, p: Payload) {
        if (ids.isEmpty()) return
        bytesSent += (p.asBytes()?.size ?: 0).toLong() * ids.size
        connections.sendPayload(ids, p)
    }

    private fun recordHops(ttl: Int) {
        val hops = (MAX_TTL - ttl + 1).coerceIn(1, MAX_TTL)
        hopHist[hops]++
    }

    // Latencia: ping/pong periódico con cada vecino directo (tiempo de ida y vuelta)
    private val pingRunnable = object : Runnable {
        override fun run() {
            for (id in connected.keys.toList()) {
                peerStats.getOrPut(id) { PeerStat(connected[id] ?: "?") }.sent++
                val o = JSONObject().put("k", "p").put("t", now())
                rawSend(listOf(id), Payload.fromBytes(o.toString().toByteArray(Charsets.UTF_8)))
            }
            handler.postDelayed(this, PING_MS)
        }
    }

    private fun handlePing(o: JSONObject, fromId: String) {
        val pong = JSONObject().put("k", "o").put("t", o.optLong("t"))
        rawSend(listOf(fromId), Payload.fromBytes(pong.toString().toByteArray(Charsets.UTF_8)))
    }

    private fun handlePong(o: JSONObject, fromId: String) {
        val rtt = now() - o.optLong("t")
        if (rtt < 0) return
        val s = peerStats.getOrPut(fromId) { PeerStat(connected[fromId] ?: "?") }
        s.recv++; s.last = rtt; s.sum += rtt
        if (rtt < s.min) s.min = rtt
        if (rtt > s.max) s.max = rtt
    }

    private fun f1(x: Double) = String.format(Locale.US, "%.1f", x)

    private fun fmtDur(ms: Long): String {
        val s = ms / 1000
        return when {
            s >= 3600 -> "${s / 3600} h ${(s % 3600) / 60} min"
            s >= 60 -> "${s / 60} min ${s % 60} s"
            else -> "$s s"
        }
    }

    private fun availabilityPct(): Int {
        accountAvailability()
        val total = now() - startMs
        return if (total <= 0) 0 else (timeWithPeers * 100 / total).toInt()
    }

    private fun hopStats(): Pair<Double, String> {
        var sum = 0; var tot = 0
        for (i in 1..MAX_TTL) { sum += i * hopHist[i]; tot += hopHist[i] }
        val avg = if (tot == 0) 0.0 else sum.toDouble() / tot
        val hist = (1..MAX_TTL).filter { hopHist[it] > 0 }.joinToString(" ") { "$it:${hopHist[it]}" }
        return Pair(avg, hist.ifEmpty { "-" })
    }

    private fun buildReport(): String {
        val sb = StringBuilder()
        val pct = availabilityPct()
        val (hopAvg, hopHistText) = hopStats()

        sb.append("RESUMEN\n")
        sb.append("Tiempo activo: ${fmtDur(now() - startMs)}\n")
        sb.append("Disponibilidad (con vecinos): $pct %\n")
        sb.append("Vecinos conectados: ${connected.size}\n")
        sb.append("Conexiones: $connectsCount   Desconexiones: $disconnectsCount\n")
        if (recoveries.isNotEmpty())
            sb.append("Recuperación tras aislamiento: prom ${f1(recoveries.average() / 1000)} s, última ${f1(recoveries.last() / 1000.0)} s\n")

        sb.append("\nMENSAJES\n")
        sb.append("Enviados: texto $sentText, fotos $sentPhotos\n")
        sb.append("Recibidos: texto $recvText, fotos $recvPhotos\n")
        sb.append("Reenviados: $forwarded   Duplicados descartados: $duplicates\n")
        sb.append("Saltos: prom ${f1(hopAvg)}   (saltos:cantidad) $hopHistText\n")

        sb.append("\nTRÁFICO\n")
        sb.append("Enviado: ${bytesSent / 1024} KB   Recibido: ${bytesReceived / 1024} KB\n")

        sb.append("\nLATENCIA (ida y vuelta con vecinos)\n")
        if (peerStats.isEmpty()) sb.append("Sin vecinos medidos todavía\n")
        for ((id, s) in peerStats) {
            val estado = if (connected.containsKey(id)) "" else " [desconectado]"
            if (s.recv > 0)
                sb.append("${s.name}$estado: últ ${s.last} ms, prom ${s.sum / s.recv} ms, mín ${s.min}, máx ${s.max}, resp ${s.recv}/${s.sent}\n")
            else
                sb.append("${s.name}$estado: sin mediciones (${s.sent} ping)\n")
        }

        sb.append("\nEVENTOS RECIENTES\n")
        if (events.isEmpty()) sb.append("-\n")
        events.takeLast(15).forEach { sb.append(it).append('\n') }
        return sb.toString()
    }

    private fun buildCsv(): String {
        val sb = StringBuilder("seccion,clave,valor\n")
        fun row(sec: String, key: String, v: Any) { sb.append("$sec,$key,$v\n") }
        val (hopAvg, _) = hopStats()
        row("resumen", "tiempo_activo_s", (now() - startMs) / 1000)
        row("resumen", "disponibilidad_pct", availabilityPct())
        row("resumen", "vecinos_conectados", connected.size)
        row("resumen", "conexiones", connectsCount)
        row("resumen", "desconexiones", disconnectsCount)
        row("resumen", "recuperacion_prom_s", if (recoveries.isEmpty()) "" else f1(recoveries.average() / 1000))
        row("mensajes", "enviados_texto", sentText)
        row("mensajes", "enviados_fotos", sentPhotos)
        row("mensajes", "recibidos_texto", recvText)
        row("mensajes", "recibidos_fotos", recvPhotos)
        row("mensajes", "reenviados", forwarded)
        row("mensajes", "duplicados", duplicates)
        row("mensajes", "saltos_prom", f1(hopAvg))
        for (i in 1..MAX_TTL) row("saltos", "n_$i", hopHist[i])
        row("trafico", "bytes_enviados", bytesSent)
        row("trafico", "bytes_recibidos", bytesReceived)
        for ((_, s) in peerStats) {
            val n = s.name.replace(",", " ")
            row("latencia", "${n}_ping_enviados", s.sent)
            row("latencia", "${n}_ping_respondidos", s.recv)
            if (s.recv > 0) {
                row("latencia", "${n}_prom_ms", s.sum / s.recv)
                row("latencia", "${n}_min_ms", s.min)
                row("latencia", "${n}_max_ms", s.max)
            }
        }
        events.forEach { row("evento", it.take(8), it.drop(10).replace(",", ";")) }
        return sb.toString()
    }

    private fun showMonitor() {
        val d = resources.displayMetrics.density
        val tv = TextView(this).apply {
            text = buildReport()
            typeface = Typeface.MONOSPACE
            textSize = 12f
            setTextIsSelectable(true)
            setPadding((16 * d).toInt(), (12 * d).toInt(), (16 * d).toInt(), (12 * d).toInt())
        }
        AlertDialog.Builder(this)
            .setTitle("Monitor de la red")
            .setView(ScrollView(this).apply { addView(tv) })
            .setPositiveButton("Actualizar") { _, _ -> showMonitor() }
            .setNeutralButton("Exportar CSV") { _, _ -> shareCsv() }
            .setNegativeButton("Cerrar", null)
            .show()
    }

    private fun shareCsv() {
        val i = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Métricas Chat Emergencia")
            putExtra(Intent.EXTRA_TEXT, buildCsv())
        }
        startActivity(Intent.createChooser(i, "Exportar métricas"))
    }

    // --------------------------- fotos ----------------------------------------
    // Una foto se comprime, se divide en trozos (<32 KB) y viaja como mensajes normales:
    // se reenvía por la malla y se sincroniza igual que el texto.
    private fun photoFile(id: String): File {
        val dir = File(filesDir, "photos")
        if (!dir.exists()) dir.mkdirs()
        return File(dir, "$id.jpg")
    }

    private fun loadPhotoBitmap(m: ChatMessage): Bitmap? {
        photoCache.get(m.id)?.let { return it }
        val f = photoFile(m.id)
        if (!f.exists()) return null
        val bmp = BitmapFactory.decodeFile(f.absolutePath) ?: return null
        photoCache.put(m.id, bmp)
        return bmp
    }

    private fun processPhoto(uri: Uri) {
        Thread {
            val data = compressImage(uri)
            runOnUiThread {
                if (data == null) Toast.makeText(this, "No se pudo leer la imagen", Toast.LENGTH_SHORT).show()
                else sendPhotoMessage(data)
            }
        }.start()
    }

    private fun encodeJpeg(src: Bitmap, side: Int, quality: Int): ByteArray {
        val scale = minOf(1f, side.toFloat() / maxOf(src.width, src.height))
        val b = if (scale < 1f)
            Bitmap.createScaledBitmap(
                src, maxOf(1, (src.width * scale).toInt()), maxOf(1, (src.height * scale).toInt()), true
            ) else src
        val out = ByteArrayOutputStream()
        b.compress(Bitmap.CompressFormat.JPEG, quality, out)
        return out.toByteArray()
    }

    /** Lee la imagen, corrige la rotación, la reduce y la comprime a JPEG. */
    private fun compressImage(uri: Uri): ByteArray? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= PHOTO_MAX_SIDE) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            var bmp = contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, opts)
            } ?: return null

            val degrees = contentResolver.openInputStream(uri)?.use {
                when (ExifInterface(it).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL
                )) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                    else -> 0f
                }
            } ?: 0f
            if (degrees != 0f) {
                val mtx = Matrix().apply { postRotate(degrees) }
                bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, mtx, true)
            }

            var side = PHOTO_MAX_SIDE
            var quality = 65
            var bytes = encodeJpeg(bmp, side, quality)
            while (bytes.size > PHOTO_MAX_BYTES && (quality > 35 || side > 320)) {
                if (quality > 35) quality -= 15 else side = (side * 0.75f).toInt()
                bytes = encodeJpeg(bmp, side, quality)
            }
            bytes
        } catch (e: Exception) {
            Log.e("EmergenciaChat", "compressImage: ${e.message}")
            null
        }
    }

    private fun sendPhotoMessage(data: ByteArray) {
        val id = UUID.randomUUID().toString()
        val chunks = (data.size + PHOTO_CHUNK - 1) / PHOTO_CHUNK
        try { photoFile(id).writeBytes(data) } catch (e: Exception) {
            Toast.makeText(this, "No se pudo guardar la foto", Toast.LENGTH_SHORT).show()
            return
        }
        val msg = ChatMessage(
            id = id, uid = myUid, sender = nickname, text = "",
            ts = System.currentTimeMillis(), ttl = MAX_TTL, sos = false,
            mine = true, photoChunks = chunks
        )
        markSeen(id)
        insertMessage(msg)
        sentPhotos++
        sendPhoto(connected.keys.toList(), msg, data)   // si no hay nadie, se sincroniza al conectar
    }

    /** Envía el encabezado del mensaje y luego los trozos de la foto. */
    private fun sendPhoto(endpointIds: List<String>, msg: ChatMessage, data: ByteArray) {
        if (endpointIds.isEmpty()) return
        rawSend(endpointIds, Payload.fromBytes(msg.copy(ttl = MAX_TTL).toBytes()))
        for (i in 0 until msg.photoChunks) {
            val from = i * PHOTO_CHUNK
            val to = minOf(data.size, from + PHOTO_CHUNK)
            val o = JSONObject().put("k", "c").put("i", msg.id).put("n", i).put("ttl", MAX_TTL)
                .put("d", Base64.encodeToString(data.copyOfRange(from, to), Base64.NO_WRAP))
            val p = Payload.fromBytes(o.toString().toByteArray(Charsets.UTF_8))
            if (i == msg.photoChunks - 1) {          // el último trozo marca la entrega completa
                payloadToMsg[p.id] = msg.id
                if (payloadToMsg.size > 1000) payloadToMsg.remove(payloadToMsg.keys.first())
            }
            rawSend(endpointIds, p)
        }
    }

    /** Sincronización: envía una foto guardada a un vecino que no la tiene (con pausa anti-repetición). */
    private fun sendStoredPhoto(endpointId: String, m: ChatMessage) {
        val key = "$endpointId:${m.id}"
        val now = System.currentTimeMillis()
        if (now - (photoSentAt[key] ?: 0L) < 90_000) return
        val f = photoFile(m.id)
        if (!f.exists()) return
        photoSentAt[key] = now
        try { sendPhoto(listOf(endpointId), m, f.readBytes()) }
        catch (e: Exception) { Log.e("EmergenciaChat", "sendStoredPhoto: ${e.message}") }
    }

    private fun handlePhotoMeta(msg: ChatMessage, fromId: String) {
        if (msg.id in seen) { duplicates++; return }
        val a = incoming.getOrPut(msg.id) { PhotoAssembly() }
        if (a.meta != null) { duplicates++; return }
        a.meta = msg
        trimIncoming()
        if (msg.ttl > 1) {
            val others = connected.keys.filter { it != fromId }
            if (others.isNotEmpty()) {
                forwarded++
                rawSend(others, Payload.fromBytes(msg.copy(ttl = msg.ttl - 1).toBytes()))
            }
        }
        checkPhotoComplete(msg.id)
    }

    private fun handleChunk(o: JSONObject, fromId: String) {
        val id = o.optString("i")
        if (id.isEmpty() || id in seen) return
        val idx = o.optInt("n", -1)
        if (idx < 0) return
        val ttl = o.optInt("ttl", 1)
        val data = try { Base64.decode(o.getString("d"), Base64.NO_WRAP) } catch (e: Exception) { return }
        val a = incoming.getOrPut(id) { PhotoAssembly() }
        if (a.chunks.containsKey(idx)) return
        a.chunks[idx] = data
        trimIncoming()
        if (ttl > 1) {
            val others = connected.keys.filter { it != fromId }
            if (others.isNotEmpty()) {
                o.put("ttl", ttl - 1)
                rawSend(others, Payload.fromBytes(o.toString().toByteArray(Charsets.UTF_8)))
            }
        }
        checkPhotoComplete(id)
    }

    private fun checkPhotoComplete(id: String) {
        val a = incoming[id] ?: return
        val meta = a.meta ?: return
        if (a.chunks.size < meta.photoChunks) return
        val out = ByteArrayOutputStream()
        for (i in 0 until meta.photoChunks) out.write(a.chunks[i] ?: return)
        try { photoFile(id).writeBytes(out.toByteArray()) } catch (e: Exception) { return }
        incoming.remove(id)
        markSeen(id)
        insertMessage(meta.copy(mine = meta.uid == myUid))
        recvPhotos++
        recordHops(meta.ttl)
    }

    private fun trimIncoming() {
        val now = System.currentTimeMillis()
        incoming.entries.removeAll { now - it.value.started > 300_000 }
        while (incoming.size > 20) incoming.remove(incoming.keys.first())
    }

    // --------------------------- almacenamiento local -------------------------
    private fun loadMessages() {
        try {
            val f = getFileStreamPath(STORE_FILE)
            if (!f.exists()) return
            val arr = JSONArray(f.readText())
            for (i in 0 until arr.length()) {
                val m = ChatMessage.fromJson(arr.getJSONObject(i))
                seen.add(m.id)
                messages.add(m.copy(mine = m.uid == myUid))
            }
            messages.sortBy { it.ts }
            adapter.notifyDataSetChanged()
            rv.scrollToPosition(messages.size - 1)
        } catch (e: Exception) { /* archivo dañado: se ignora */ }
    }

    private fun saveMessages() {
        try {
            val real = messages.filter { !it.system }
            if (real.size > MAX_STORED) {
                val dropped = real.take(real.size - MAX_STORED)
                dropped.forEach { if (it.photoChunks > 0) photoFile(it.id).delete() }
                messages.removeAll(dropped.toSet())
                adapter.notifyDataSetChanged()
            }
            val arr = JSONArray()
            messages.filter { !it.system }.forEach { arr.put(it.toJson()) }
            openFileOutput(STORE_FILE, Context.MODE_PRIVATE).use {
                it.write(arr.toString().toByteArray(Charsets.UTF_8))
            }
        } catch (e: Exception) { /* sin espacio u otro error: se ignora */ }
    }

    private fun loadDelivery() {
        try {
            val f = getFileStreamPath(DELIVERY_FILE)
            if (!f.exists()) return
            val o = JSONObject(f.readText())
            o.keys().forEach { id ->
                val a = o.getJSONArray(id)
                val s = LinkedHashSet<String>()
                for (i in 0 until a.length()) s.add(a.getString(i))
                delivered[id] = s
            }
        } catch (e: Exception) { /* se ignora */ }
    }

    private fun saveDelivery() {
        try {
            val ids = messages.filter { !it.system }.map { it.id }.toHashSet()
            val o = JSONObject()
            delivered.forEach { (id, names) -> if (id in ids) o.put(id, JSONArray(names.toList())) }
            openFileOutput(DELIVERY_FILE, Context.MODE_PRIVATE).use {
                it.write(o.toString().toByteArray(Charsets.UTF_8))
            }
        } catch (e: Exception) { /* se ignora */ }
    }

    /** Ventana que aparece al tocar un mensaje. */
    private fun showDeliveryDialog(m: ChatMessage) {
        val names = delivered[m.id]?.toList().orEmpty()
        val list = names.joinToString("\n") { "• $it" }
        val text = if (m.mine) {
            if (names.isEmpty())
                "Todavía no se ha enviado a ningún dispositivo. Se enviará automáticamente cuando se conecte alguno."
            else "Enviado a:\n$list"
        } else {
            if (names.isEmpty()) "Mensaje de ${m.sender}."
            else "Mensaje de ${m.sender}.\n\nReenviado por ti a:\n$list"
        }
        val builder = AlertDialog.Builder(this)
            .setTitle("Estado del mensaje")
            .setPositiveButton("Cerrar", null)
        val bmp = if (m.photoChunks > 0) loadPhotoBitmap(m) else null
        if (bmp != null) {
            val d = resources.displayMetrics.density
            val msgText = text
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding((20 * d).toInt(), (12 * d).toInt(), (20 * d).toInt(), 0)
            }
            box.addView(
                ImageView(this).apply {
                    setImageBitmap(bmp); adjustViewBounds = true; maxHeight = (360 * d).toInt()
                },
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
            box.addView(TextView(this).apply {
                this.text = msgText
                setPadding(0, (12 * d).toInt(), 0, 0)
            })
            builder.setView(box)
        } else {
            builder.setMessage(text)
        }
        builder.show()
    }

    // --------------------------- UI --------------------------------------------
    /** Inserta ordenado por hora de envío (los del historial pueden ser antiguos). */
    private fun insertMessage(m: ChatMessage) {
        var idx = messages.size
        while (idx > 0 && messages[idx - 1].ts > m.ts) idx--
        messages.add(idx, m)
        adapter.notifyItemInserted(idx)
        if (idx == messages.size - 1) rv.scrollToPosition(idx)
        if (!m.system) saveMessages()
    }

    private fun addSystem(text: String) = insertMessage(
        ChatMessage(UUID.randomUUID().toString(), "", "", text, System.currentTimeMillis(), 0, false, system = true)
    )

    private fun updateStatus() {
        tvStatus.text = when {
            connected.isNotEmpty() ->
                "Conectado a ${connected.size}: ${connected.values.joinToString(", ")}"
            radioError ->
                "No se pudo iniciar la búsqueda. Revisa Wi-Fi, Bluetooth, Ubicación y permisos."
            else -> "Buscando dispositivos cercanos…"
        }
    }
}