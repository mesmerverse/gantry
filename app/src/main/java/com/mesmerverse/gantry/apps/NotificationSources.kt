package com.mesmerverse.gantry.apps

import android.content.Context
import android.os.UserHandle
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.mesmerverse.gantry.media.NotifInfo
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * Who a notification is from. Usually that's its package, but every web app
 * installed from one browser posts under the browser's package, so a website's
 * notifications also carry the site's [origin].
 */
data class NotificationSource(val userHash: Int, val packageName: String, val origin: String?) {

    /** Key of the notification map: "userHash/package", plus "#origin" for a website. */
    val key: String
        get() = "$userHash/$packageName" + origin?.let { "#$it" }.orEmpty()

    /** The site's address as people write it: "example.com". */
    val siteName: String?
        get() = origin?.substringAfter("://")?.removePrefix("www.")

    fun matches(app: AppEntry): Boolean =
        app.user.hashCode() == userHash && app.componentName.packageName == packageName

    companion object {
        fun parse(key: String): NotificationSource {
            val rest = key.substringAfter('/')
            return NotificationSource(
                userHash = key.substringBefore('/').toIntOrNull() ?: 0,
                packageName = rest.substringBefore('#'),
                origin = rest.substringAfter('#', "").ifEmpty { null },
            )
        }

        fun of(user: UserHandle, packageName: String, channelId: String?, tag: String?) =
            NotificationSource(user.hashCode(), packageName, webOrigin(channelId, tag))

        /**
         * The website behind a Chromium-based browser's notification, or null.
         * Each site has its own channel, "web:<origin>;<time>"; the tag
         * ("p#<origin>/#...") covers posts that use a shared channel.
         */
        fun webOrigin(channelId: String?, tag: String?): String? =
            channelId?.let { WEB_CHANNEL.find(it) }?.groupValues?.get(1)
                ?: tag?.let { WEB_TAG.find(it) }?.groupValues?.get(1)

        private val WEB_CHANNEL = Regex("^web:(https?://[^/;#]+)")
        private val WEB_TAG = Regex("^p#(https?://[^/;#]+)")
    }
}

/**
 * The app to show for a notification. A website's is the web app the user
 * linked it to, if still pinned; otherwise the browser. Never another pinned
 * shortcut that merely shares the package.
 */
fun appForNotification(
    source: NotificationSource,
    apps: List<AppEntry>,
    links: Map<String, String>,
): AppEntry? = linkedApp(source, apps, links)
    ?: apps.firstOrNull { it.shortcutId == null && source.matches(it) }

/** The pinned web app the user linked this website to; null when none (or it's gone). */
fun linkedApp(
    source: NotificationSource,
    apps: List<AppEntry>,
    links: Map<String, String>,
): AppEntry? = source.origin
    ?.let { links[source.key] }
    ?.let { appKey -> apps.firstOrNull { it.key == appKey } }

/** Waiting notifications per [AppEntry.key]; apps with none are absent. */
fun notificationBadges(
    notifications: Map<String, NotifInfo>,
    apps: List<AppEntry>,
    links: Map<String, String>,
): Map<String, Int> {
    val badges = HashMap<String, Int>()
    notifications.forEach { (key, info) ->
        val source = NotificationSource.parse(key)
        val linked = linkedApp(source, apps, links)
        val targets = if (linked != null) listOf(linked)
        else apps.filter { it.shortcutId == null && source.matches(it) }
        targets.forEach { badges[it.key] = (badges[it.key] ?: 0) + info.count }
    }
    return badges
}

/**
 * Which pinned web app each website's notifications belong to. Android doesn't
 * tell a launcher what address a pinned web app opens, so the user says once.
 */
class NotificationLinkRepository(private val context: Context) {

    /** [NotificationSource.key] -> [AppEntry.key], or [NO_APP] for "it's just a website". */
    val links: Flow<Map<String, String>> = context.dataStore.data.map { prefs ->
        prefs.asMap().entries
            .filter { it.key.name.startsWith(PREFIX) }
            .associate { it.key.name.removePrefix(PREFIX) to it.value as String }
    }

    suspend fun setLink(sourceKey: String, appKey: String) {
        context.dataStore.edit { it[stringPreferencesKey(PREFIX + sourceKey)] = appKey }
    }

    companion object {
        const val NO_APP = ""
        private const val PREFIX = "web_notif_app_"
    }
}
