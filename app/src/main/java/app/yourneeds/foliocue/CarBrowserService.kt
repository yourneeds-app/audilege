package app.yourneeds.foliocue

import android.content.*
import android.content.pm.PackageManager
import android.media.browse.MediaBrowser.MediaItem
import android.media.session.MediaSessionManager
import android.os.Bundle
import android.os.IBinder
import android.service.media.MediaBrowserService
import kotlinx.coroutines.*

/** Export only the browse protocol. PlaybackService and its notification commands stay private. */
class CarBrowserService : MediaBrowserService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var bound = false
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            if (sessionToken == null) sessionToken = (binder as PlaybackService.SessionBinder).token
        }
        override fun onServiceDisconnected(name: ComponentName) { stopSelf() }
    }

    override fun onGetRoot(clientPackageName: String, clientUid: Int, rootHints: Bundle?): BrowserRoot? {
        if (clientPackageName !in packageManager.getPackagesForUid(clientUid).orEmpty()) return null
        val host = MediaSessionManager.RemoteUserInfo(clientPackageName,-1,clientUid)
        val trusted = getSystemService(MediaSessionManager::class.java).isTrustedForMediaControl(host)
        val projection = clientPackageName == "com.google.android.projection.gearhead" &&
            packageManager.checkSignatures(clientPackageName, "com.google.android.gms") == PackageManager.SIGNATURE_MATCH
        if (clientUid != applicationInfo.uid && !trusted && !projection) return null
        if (!bound) bound = bindService(Intent(this,PlaybackService::class.java),connection,BIND_AUTO_CREATE)
        return if (bound) BrowserRoot("root",null) else null
    }

    override fun onLoadChildren(parentId: String, result: Result<MutableList<MediaItem>>) {
        result.detach()
        scope.launch {
            val items = try {
                withContext(Dispatchers.IO) { CarLibrary(applicationContext).children(parentId) }
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { emptyList() }
            result.sendResult(items.toMutableList())
        }
    }

    override fun onDestroy() {
        scope.cancel()
        if (bound) unbindService(connection)
        super.onDestroy()
    }
}
