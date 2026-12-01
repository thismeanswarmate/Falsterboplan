package com.falsterboplan.lights.reminders

import android.content.Context
import com.falsterboplan.lights.data.HubJson
import com.falsterboplan.lights.data.SyncState
import com.google.android.gms.tasks.Tasks
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.QuerySnapshot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.TimeUnit

/**
 * The household's reminders. Like the to-buy list they live in Firestore (collection "reminders",
 * one document per reminder holding it as JSON) so every signed-in phone has the same ones, with a
 * copy on the phone that the alarm code reads even when the app isn't running.
 */
object Reminders {
    private const val COLLECTION = "reminders"

    private var flow: MutableStateFlow<List<Reminder>>? = null
    private val state = MutableStateFlow<SyncState>(SyncState.Local)
    val sync: StateFlow<SyncState> = state
    private var registration: ListenerRegistration? = null

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences("reminders", Context.MODE_PRIVATE)

    private fun load(context: Context): List<Reminder> =
        prefs(context).getString("list", null)?.let { runCatching { HubJson.decodeFromString<List<Reminder>>(it) }.getOrNull() }.orEmpty()

    private fun save(context: Context, list: List<Reminder>) =
        prefs(context).edit().putString("list", HubJson.encodeToString(list)).apply()

    /** The reminders as last known on this phone, without touching the network. */
    fun cached(context: Context): List<Reminder> = flow?.value ?: load(context)

    @Synchronized
    fun items(context: Context): StateFlow<List<Reminder>> {
        val current = flow ?: MutableStateFlow(load(context)).also { flow = it }
        start(context)
        return current
    }

    private fun database(context: Context): FirebaseFirestore? = runCatching {
        if (FirebaseApp.getApps(context).isEmpty() || FirebaseAuth.getInstance().currentUser == null) null
        else FirebaseFirestore.getInstance()
    }.getOrNull()

    /** Drops and re-opens the connection; call after signing in or out. */
    @Synchronized
    fun restart(context: Context) {
        registration?.remove()
        registration = null
        state.value = SyncState.Local
        start(context)
    }

    private fun read(snapshot: QuerySnapshot): List<Reminder> = snapshot.documents.mapNotNull { doc ->
        (doc.get("json") as? String)?.let { runCatching { HubJson.decodeFromString<Reminder>(it) }.getOrNull() }
    }

    /** Takes over a fresh copy from the shared list; reminders made here while offline are sent up first. */
    private fun adopt(context: Context, db: FirebaseFirestore, snapshot: QuerySnapshot) {
        val app = context.applicationContext
        val items = items(app) as MutableStateFlow<List<Reminder>>
        var remote = read(snapshot)
        val prefs = prefs(app)
        if (!prefs.getBoolean("uploaded", false)) {
            if (snapshot.metadata.isFromCache) return
            val mine = items.value.filter { local -> remote.none { it.id == local.id } }
            if (mine.isNotEmpty()) {
                val batch = db.batch()
                mine.forEach { batch.set(db.collection(COLLECTION).document(it.id.toString()), mapOf("json" to HubJson.encodeToString(it))) }
                batch.commit()
                remote = remote + mine
            }
            prefs.edit().putBoolean("uploaded", true).apply()
        }
        items.value = remote
        save(app, remote)
        state.value = SyncState.Shared
        ReminderScheduler.reschedule(app)
    }

    @Synchronized
    private fun start(context: Context) {
        if (registration != null) return
        val app = context.applicationContext
        val db = database(app) ?: return
        registration = db.collection(COLLECTION).addSnapshotListener { snapshot, error ->
            if (error != null || snapshot == null) {
                state.value = SyncState.Failed(error?.message ?: "okänt fel")
            } else {
                adopt(app, db, snapshot)
            }
        }
    }

    /**
     * Fetches the shared list once, for the background job that keeps this phone's alarms right
     * when someone else adds a reminder and the app isn't open. Blocking; call off the main thread.
     */
    fun refreshNow(context: Context) {
        val app = context.applicationContext
        val db = database(app) ?: return
        runCatching { Tasks.await(db.collection(COLLECTION).get(), 20, TimeUnit.SECONDS) }.getOrNull()?.let { adopt(app, db, it) }
    }

    /** Applies [transform] here at once and sends the difference to the shared list. */
    @Synchronized
    fun change(context: Context, transform: (List<Reminder>) -> List<Reminder>) {
        val app = context.applicationContext
        val items = items(app) as MutableStateFlow<List<Reminder>>
        val before = items.value
        val after = transform(before)
        items.value = after
        save(app, after)
        ReminderScheduler.reschedule(app)

        val db = database(app) ?: return
        val old = before.associateBy { it.id }
        val batch = db.batch()
        after.filter { old[it.id] != it }.forEach {
            batch.set(db.collection(COLLECTION).document(it.id.toString()), mapOf("json" to HubJson.encodeToString(it)))
        }
        (old.keys - after.map { it.id }.toSet()).forEach { batch.delete(db.collection(COLLECTION).document(it.toString())) }
        batch.commit()
    }
}
